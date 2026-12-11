package dev.joao.skeptic.workflows.internal.analyse;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.index.entry.SurfaceCheck;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The entry point cross-checks of DESIGN §9.5 as facts of the head (WF-5): IDX-2's GraphQL schema check (each root
 * field of the schema files against the resolvers the index found) and the overlay's {@code route} and
 * {@code gql-field} surfaces against the index's entry points ({@link SurfaceCheck}).
 *
 * <p>Both are {@link FactKind#ENTRY_POINT_REACHED} facts with {@code check} in the payload ({@code graphql-schema} or
 * {@code overlay-surfaces}) until the facts kinds have their own. A check that could not run, because the head is not
 * indexed, says so ({@code available: false}). With no schema file, or no overlay, there is nothing to check and no
 * fact. Mismatches in the PR's changed files come first, and each list holds at most {@value #ITEMS}.
 */
public final class CrossCheckFacts {
    /** The most mismatches a fact lists, each kind. */
    public static final int ITEMS = 50;

    private CrossCheckFacts() {}

    /** The GraphQL schema check of the head, from the index. */
    public static List<Fact> schema(
            CommitSha head, IndexAvailability headIndex, Optional<EntryPointCheck> check, Set<RepoPath> changed) {
        if (headIndex != IndexAvailability.READY) {
            return List.of(unavailable(head, "graphql-schema", "GraphQL schema check", headIndex));
        }
        if (check.isEmpty()) {
            return List.of();
        }
        EntryPointCheck.Summary summary = check.get().summary();
        ObjectNode payload = AnalyseJson.mapper().createObjectNode();
        payload.put("check", "graphql-schema");
        payload.put("available", true);
        payload.put("schemaFiles", summary.schemaFiles());
        payload.put("matched", summary.matched());
        payload.put("matchRate", summary.matchRate());
        int cut = fields(payload.putArray("withoutResolver"), check.get().withoutResolver(), changed)
                + fields(payload.putArray("withoutSchemaField"), check.get().withoutSchemaField(), changed);
        payload.put("cut", cut);
        String title = String.format(
                Locale.ROOT,
                "GraphQL schema check at the head: %d root fields matched, %d schema fields without a resolver, %d"
                        + " resolvers without a schema field",
                summary.matched(),
                summary.withoutResolver(),
                summary.withoutSchemaField());
        return List.of(fact(head, title, payload));
    }

    /** The overlay's surfaces against the head's entry points. */
    public static List<Fact> surfaces(
            CommitSha head,
            IndexAvailability headIndex,
            Optional<List<OverlaySurface>> surfaces,
            List<EntryPointFact> entryPoints,
            Set<RepoPath> changed) {
        if (surfaces.isEmpty()) {
            return List.of();
        }
        if (headIndex != IndexAvailability.READY) {
            return List.of(unavailable(head, "overlay-surfaces", "Overlay surface check", headIndex));
        }
        List<SurfaceCheck.Surface> converted =
                surfaces.get().stream().map(CrossCheckFacts::surface).toList();
        List<SurfaceCheck.Mismatch> mismatches = SurfaceCheck.check(converted, entryPoints);
        List<SurfaceCheck.Mismatch> noEntryPoint = byProblem(mismatches, SurfaceCheck.Problem.NO_ENTRY_POINT, changed);
        List<SurfaceCheck.Mismatch> noSurface = byProblem(mismatches, SurfaceCheck.Problem.NO_SURFACE, changed);
        ObjectNode payload = AnalyseJson.mapper().createObjectNode();
        payload.put("check", "overlay-surfaces");
        payload.put("available", true);
        payload.put("surfaces", converted.size());
        payload.put("entryPoints", entryPoints.size());
        int cut = mismatches(payload.putArray("withoutEntryPoint"), noEntryPoint)
                + mismatches(payload.putArray("withoutSurface"), noSurface);
        payload.put("cut", cut);
        String title = String.format(
                Locale.ROOT,
                "Overlay surface check at the head: %d of %d surfaces without an entry point, %d entry points without"
                        + " a surface",
                noEntryPoint.size(),
                converted.size(),
                noSurface.size());
        return List.of(fact(head, title, payload));
    }

    static SurfaceCheck.Surface surface(OverlaySurface surface) {
        return switch (surface) {
            // A route without a verb matches every verb
            case OverlaySurface.Route r -> new SurfaceCheck.Route(r.verb().orElse("ANY"), r.path(), r.file(), r.line());
            case OverlaySurface.GqlField g -> new SurfaceCheck.GqlField(g.type(), g.field(), g.file(), g.line());
        };
    }

    private static List<SurfaceCheck.Mismatch> byProblem(
            List<SurfaceCheck.Mismatch> mismatches, SurfaceCheck.Problem problem, Set<RepoPath> changed) {
        return mismatches.stream()
                .filter(m -> m.problem() == problem)
                .sorted(Comparator.comparing(m -> !inChanged(m.at(), changed)))
                .toList();
    }

    private static int mismatches(ArrayNode out, List<SurfaceCheck.Mismatch> mismatches) {
        for (SurfaceCheck.Mismatch m : mismatches.subList(0, Math.min(ITEMS, mismatches.size()))) {
            ObjectNode item = out.addObject().put("key", m.key()).put("at", m.at());
            m.entryPoint().ifPresent(e -> item.put("symbol", e.symbol().value()));
            m.surface().ifPresent(s -> item.put("file", s.file().value()));
        }
        return Math.max(0, mismatches.size() - ITEMS);
    }

    private static int fields(ArrayNode out, List<EntryPointCheck.CheckedField> fields, Set<RepoPath> changed) {
        List<EntryPointCheck.CheckedField> ordered = new ArrayList<>(fields);
        ordered.sort(Comparator.comparing(f -> !changed.contains(f.path())));
        for (EntryPointCheck.CheckedField f : ordered.subList(0, Math.min(ITEMS, ordered.size()))) {
            ObjectNode item =
                    out.addObject().put("field", f.type() + "." + f.field()).put("at", f.at());
            f.resolver().ifPresent(r -> item.put("resolver", r.value()));
        }
        return Math.max(0, ordered.size() - ITEMS);
    }

    /** True when {@code at} ({@code path:line}) is in one of the changed files. */
    private static boolean inChanged(String at, Set<RepoPath> changed) {
        int colon = at.lastIndexOf(':');
        String path = colon < 0 ? at : at.substring(0, colon);
        return changed.stream().anyMatch(p -> p.value().equals(path));
    }

    private static Fact unavailable(CommitSha head, String check, String name, IndexAvailability headIndex) {
        ObjectNode payload = AnalyseJson.mapper().createObjectNode();
        payload.put("check", check);
        payload.put("available", false);
        payload.put("headIndex", headIndex.name());
        return fact(
                head,
                name + " unknown: the head index is "
                        + headIndex.name().toLowerCase(Locale.ROOT).replace('_', ' '),
                payload);
    }

    private static Fact fact(CommitSha head, String title, ObjectNode payload) {
        return new Fact(
                "F0",
                FactKind.ENTRY_POINT_REACHED,
                FactSource.INDEX,
                head,
                title,
                AnalyseJson.mapper().writeValueAsString(payload));
    }
}
