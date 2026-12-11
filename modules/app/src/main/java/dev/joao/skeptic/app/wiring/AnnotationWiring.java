package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.analyse.annotation.PlanAnnotations;
import dev.joao.skeptic.analyse.annotation.PlanAnnotations.StoredPlan;
import dev.joao.skeptic.app.api.annotations.AnnotationPages;
import dev.joao.skeptic.app.api.annotations.AnnotationSourceSpec;
import dev.joao.skeptic.app.api.annotations.NotServed;
import dev.joao.skeptic.app.api.overlay.OverlayFeature;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.annotation.FindingAnnotations;
import dev.joao.skeptic.findings.annotation.HintAnnotations;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.overlay.annotation.OverlayAnnotations;
import dev.joao.skeptic.overlay.read.OverlayReader;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.annotation.ThreadAnnotations;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The annotation page's providers ({@code docs/design/code-refs-and-annotations.md} §3.4), one per store, in page
 * order: findings (with flow steps and proposal evidence), hints, threads, the plan, the overlay, and the graph notes
 * and explanation REF-4 adds, listed as not run until then. Each with the version token its cache and {@code ETag}
 * are keyed by. Every provider is read-only.
 */
@Configuration(proxyBeanMethods = false)
public class AnnotationWiring {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Bean
    AnnotationPages annotationPages(
            DataSource dataSource,
            MigratedSchema migrated,
            FindingQuery findings,
            PendingEdits edits,
            PrSnapshots snapshots,
            StoredPlans plans,
            OverlayFeature overlayFeature,
            ObjectProvider<OverlayReader> overlayReader,
            GitObjects git,
            DiffSource diffs,
            LineMapper lines,
            CodeFacts facts) {
        AnchorService anchors = AnchorService.create(git, diffs, lines);
        FindingAnnotations findingAnnotations = FindingAnnotations.sqlite(dataSource, findings, edits, anchors);
        HintAnnotations hints = HintAnnotations.sqlite(
                dataSource, (pr, head) -> snapshots.at(pr, head).map(PrSnapshot::mergeBase), anchors);
        ThreadAnnotations threads = ThreadAnnotations.sqlite(snapshots, dataSource);
        PlanAnnotations.PlanReader planReader = (pr, head) -> storedPlan(plans, pr, head);
        PlanAnnotations plan = new PlanAnnotations(planReader);
        OverlayAnnotations overlay =
                overlay(overlayFeature, Optional.ofNullable(overlayReader.getIfAvailable()), planReader);
        return new AnnotationPages(
                List.of(
                        new AnnotationSourceSpec(findingAnnotations, (pr, head) -> findingAnnotations.version(pr)),
                        new AnnotationSourceSpec(hints, (pr, head) -> hints.version(pr)),
                        new AnnotationSourceSpec(threads, (pr, head) -> threads.version(pr)),
                        new AnnotationSourceSpec(plan, plan::version),
                        new AnnotationSourceSpec(overlay, overlay::version),
                        new AnnotationSourceSpec(
                                new NotServed(
                                        "graph-notes",
                                        Set.of(AnnotationKind.GRAPH_NOTE),
                                        "Skeptic does not keep graph notes yet"),
                                (pr, head) -> "none"),
                        new AnnotationSourceSpec(
                                new NotServed(
                                        "explanation",
                                        Set.of(AnnotationKind.STAGE_NOTE),
                                        "Skeptic does not serve the explanation's stage notes here yet"),
                                (pr, head) -> "none")),
                lines,
                git,
                diffs,
                facts,
                (pr, head) -> renames(plans, pr, head));
    }

    /** The plan of the head, else the PR's newest. */
    static Optional<StoredPlan> storedPlan(StoredPlans plans, PrNumber pr, CommitSha head) {
        return plans.analysed(pr, head).or(() -> plans.latest(pr)).map(AnnotationWiring::stored);
    }

    private static StoredPlan stored(AnalysedPlan a) {
        return new StoredPlan(a.plan(), a.mergeBase(), Optional.of(a.job()), a.analysedAt());
    }

    private static OverlayAnnotations overlay(
            OverlayFeature feature, Optional<OverlayReader> reader, PlanAnnotations.PlanReader plans) {
        if (reader.isEmpty() || !feature.on()) {
            return OverlayAnnotations.off(feature.off().orElse("The overlay is off"));
        }
        OverlayReader r = reader.get();
        return OverlayAnnotations.of(
                r,
                (pr, head) -> {
                    Optional<StoredPlan> plan = plans.plan(pr, head);
                    return PlanAnnotations.changedSymbols(plan)
                            .map(symbols -> new OverlayAnnotations.Symbols(
                                    symbols, plan.orElseThrow().analysedAt()));
                },
                () -> r.status().loadedAt());
    }

    /**
     * A changed signature's base id and head id, from the bundles of the head's own plan: what a symbol ref of the
     * base or an older head is called at the head. Empty without a plan of that head.
     */
    static Map<SymbolId, SymbolId> renames(StoredPlans plans, PrNumber pr, CommitSha head) {
        Map<SymbolId, SymbolId> renames = new HashMap<>();
        plans.plan(pr, head)
                .ifPresent(plan -> plan.units().forEach(unit -> {
                    JsonNode bundle;
                    try {
                        bundle = MAPPER.readTree(unit.bundleJson());
                    } catch (RuntimeException e) {
                        return;
                    }
                    for (JsonNode symbol : bundle.path("symbols")) {
                        JsonNode base = symbol.path("baseId");
                        JsonNode headId = symbol.path("headId");
                        if (base.isString()
                                && headId.isString()
                                && !base.asString().equals(headId.asString())) {
                            try {
                                renames.put(SymbolId.of(base.asString()), SymbolId.of(headId.asString()));
                            } catch (IllegalArgumentException e) {
                                // An id the model refuses renames nothing
                            }
                        }
                    }
                }));
        return Map.copyOf(renames);
    }
}
