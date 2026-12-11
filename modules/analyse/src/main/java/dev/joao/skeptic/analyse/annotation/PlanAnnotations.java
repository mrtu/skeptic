package dev.joao.skeptic.analyse.annotation;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationOwner;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.AnnotationStatus;
import dev.joao.skeptic.core.annotation.AnnotationStatus.Tone;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The stored plan's signals, story nodes and impacted points as annotations ({@code
 * docs/design/code-refs-and-annotations.md} §3.5), at the plan's head. Read-only.
 *
 * <ul>
 *   <li>{@code signal:pr:<n>} for a PR-wide signal, {@code signal:<unit>:<n>} for a unit's: a symbol ref when it names
 *       a symbol (with its line when it has a path and line), else lines, else the whole file. A signal on nothing is
 *       left out.
 *   <li>{@code story-node:<story>:<index>}: a node with a symbol, as an edge from its parent's symbol when the parent
 *       has one, else the symbol. Source {@code OVERLAY} for a node the overlay's flow added. A node without a symbol
 *       (folded, files) is left out.
 *   <li>{@code impacted-point:<story>:<index>}: the same ref for each changed node. A removed symbol is a BASE ref at
 *       the merge-base, since it is not at the head.
 * </ul>
 *
 * <p>The plan of the requested head is read, else the PR's newest, whose annotations are then {@code HEAD_CHANGED}.
 * No plan at all is {@link AnnotationBatch.State#NOT_RUN}.
 */
public final class PlanAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "plan";

    /** The most symbols {@link #changedSymbols} gives, for the overlay's notes. */
    public static final int CHANGED_SYMBOLS_MAX = 200;

    private static final Set<AnnotationKind> KINDS =
            EnumSet.of(AnnotationKind.SIGNAL, AnnotationKind.STORY_NODE, AnnotationKind.IMPACTED_POINT);

    /**
     * A plan as the analyse job stored it.
     *
     * @param mergeBase the merge-base of the plan's head, where removed symbols are
     * @param analysedAt when it was stored
     */
    public record StoredPlan(Plan plan, CommitSha mergeBase, Optional<JobId> job, Instant analysedAt) {}

    /** The plan to show at a head: that head's, else the PR's newest. */
    @FunctionalInterface
    public interface PlanReader {
        Optional<StoredPlan> plan(PrNumber pr, CommitSha head);
    }

    private final PlanReader plans;

    public PlanAnnotations(PlanReader plans) {
        this.plans = plans;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return KINDS;
    }

    /** A token that changes whenever the plan this provider reads at the head does: its head and when it was stored. */
    public String version(PrNumber pr, CommitSha head) {
        return plans.plan(pr, head)
                .map(p -> p.plan().head().hex() + "@" + p.analysedAt())
                .orElse("none");
    }

    /**
     * The symbols the plan's units cover, in unit order, without repeats and at most {@value #CHANGED_SYMBOLS_MAX}:
     * the PR's changed symbols, whose overlay notes the overlay provider serves. Empty without a plan.
     */
    public static Optional<List<SymbolId>> changedSymbols(Optional<StoredPlan> plan) {
        return plan.map(p -> {
            Set<SymbolId> symbols = new LinkedHashSet<>();
            for (ReviewUnit unit : p.plan().units()) {
                for (SymbolId s : unit.symbols()) {
                    if (symbols.size() < CHANGED_SYMBOLS_MAX) {
                        symbols.add(s);
                    }
                }
            }
            return List.copyOf(symbols);
        });
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        Optional<StoredPlan> stored = plans.plan(query.pr(), query.head());
        if (stored.isEmpty()) {
            return AnnotationBatch.empty(AnnotationBatch.State.NOT_RUN, "No plan for this PR yet: run analyse");
        }
        StoredPlan plan = stored.get();
        if (!plan.plan().pr().equals(query.pr())) {
            return AnnotationBatch.ok(List.of());
        }
        List<Annotation> all = new ArrayList<>();
        signals(plan, "pr", plan.plan().signals(), query, all);
        for (ReviewUnit unit : plan.plan().units()) {
            signals(plan, unit.id(), unit.signals(), query, all);
        }
        for (Story story : plan.plan().stories()) {
            story(plan, story, query, all);
        }
        return AnnotationBatch.ok(all.stream().filter(query::wants).toList());
    }

    private static void signals(
            StoredPlan plan, String scope, List<Signal> signals, AnnotationQuery query, List<Annotation> out) {
        if (!query.wants(AnnotationKind.SIGNAL, AnnotationSource.ANALYSIS)) {
            return;
        }
        CommitSha head = plan.plan().head();
        for (int i = 0; i < signals.size(); i++) {
            Signal s = signals.get(i);
            try {
                Optional<CodeRef> ref = signalRef(head, s);
                if (ref.isEmpty()) {
                    continue;
                }
                out.add(new Annotation(
                        "signal:" + scope + ":" + (i + 1),
                        AnnotationKind.SIGNAL,
                        AnnotationSource.ANALYSIS,
                        List.of(AnnotationTarget.of(ref.get(), AnnotationTarget.Role.PRIMARY)),
                        Annotation.cut(s.message(), Annotation.TITLE_MAX),
                        Optional.empty(),
                        AnnotationStatus.of("signal", Tone.NEUTRAL),
                        new AnnotationData.Signal(s.kind(), s.weight()),
                        provenance(plan, query),
                        AnnotationOwner.of("plan", query.pr().value() + ":" + scope)));
            } catch (IllegalArgumentException e) {
                // A signal a ref or the model refuses stays on the plan's own screen
            }
        }
    }

    static Optional<CodeRef> signalRef(CommitSha head, Signal s) {
        Optional<LineRange> lines =
                s.path().isPresent() && s.line().isPresent() && s.line().getAsInt() >= 1
                        ? Optional.of(LineRange.line(s.line().getAsInt()))
                        : Optional.empty();
        if (s.symbol().isPresent()) {
            return Optional.of(new CodeRef(
                    head,
                    Side.HEAD,
                    lines.isPresent() ? s.path() : Optional.empty(),
                    lines,
                    s.symbol(),
                    Optional.empty()));
        }
        if (s.path().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(
                lines.isPresent()
                        ? CodeRef.lines(head, Side.HEAD, s.path().get(), lines.get())
                        : CodeRef.file(head, Side.HEAD, s.path().get()));
    }

    private static void story(StoredPlan plan, Story story, AnnotationQuery query, List<Annotation> out) {
        for (StoryNode node : story.tree()) {
            if (node.symbol().isEmpty()) {
                continue;
            }
            try {
                CodeRef ref = nodeRef(plan, story, node);
                String title = node.label().isBlank() ? node.symbol().get().value() : node.label();
                AnnotationOwner owner = AnnotationOwner.of("plan", query.pr().value() + ":" + story.id());
                String id = story.id() + ":" + node.index();
                out.add(new Annotation(
                        "story-node:" + id,
                        AnnotationKind.STORY_NODE,
                        node.overlay() ? AnnotationSource.OVERLAY : AnnotationSource.ANALYSIS,
                        List.of(AnnotationTarget.of(ref, AnnotationTarget.Role.PRIMARY)),
                        Annotation.cut(title, Annotation.TITLE_MAX),
                        Optional.empty(),
                        node.changed()
                                ? AnnotationStatus.of("changed", Tone.ATTENTION)
                                : AnnotationStatus.of("unchanged", Tone.NEUTRAL),
                        new AnnotationData.StoryNode(story.id(), node.index(), node.edge()),
                        provenance(plan, query),
                        owner));
                if (node.changed()) {
                    out.add(new Annotation(
                            "impacted-point:" + id,
                            AnnotationKind.IMPACTED_POINT,
                            AnnotationSource.ANALYSIS,
                            List.of(AnnotationTarget.of(ref, AnnotationTarget.Role.PRIMARY)),
                            Annotation.cut(title + " changed", Annotation.TITLE_MAX),
                            Optional.empty(),
                            AnnotationStatus.of("changed", Tone.ATTENTION),
                            new AnnotationData.ImpactedPoint(
                                    story.id(),
                                    node.changeKinds().stream()
                                            .filter(k -> k.matches("[!-~]{1,100}"))
                                            .limit(10)
                                            .toList()),
                            provenance(plan, query),
                            owner));
                }
            } catch (IllegalArgumentException e) {
                // A node the model refuses (an id with spaces, a symbol a ref cannot hold) stays in the plan's tree
            }
        }
    }

    /** A node's ref: an edge from its parent's symbol when the parent has one, else its symbol. */
    static CodeRef nodeRef(StoredPlan plan, Story story, StoryNode node) {
        SymbolId symbol = node.symbol().orElseThrow();
        boolean removed = node.changeKinds().contains("removed");
        CommitSha commit = removed ? plan.mergeBase() : plan.plan().head();
        Side side = removed ? Side.BASE : Side.HEAD;
        Optional<SymbolId> parent = node.parent().isPresent()
                ? story.tree().stream()
                        .filter(n -> n.index() == node.parent().getAsInt())
                        .findFirst()
                        .flatMap(StoryNode::symbol)
                : Optional.empty();
        return parent.map(p -> CodeRef.edge(commit, side, p, symbol))
                .orElseGet(() -> CodeRef.symbol(commit, side, symbol));
    }

    private static AnnotationProvenance provenance(StoredPlan plan, AnnotationQuery query) {
        CommitSha head = plan.plan().head();
        return new AnnotationProvenance(
                plan.job(),
                head,
                plan.analysedAt(),
                Optional.empty(),
                head.equals(query.head())
                        ? Optional.empty()
                        : Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED));
    }
}
