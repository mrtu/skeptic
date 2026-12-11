package dev.joao.skeptic.workflows.internal.explain;

import dev.joao.skeptic.ai.rundir.ExplainSpec;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.DerivedAnchor;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.workflows.explain.ExplainHints;
import dev.joao.skeptic.workflows.explain.ExplainOverlay;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * What an explanation's agent receives (AI-9, explain-mode §7): each story of the pinned plan as a call tree with its
 * symbols' signatures, the diff hunks inside its changed symbols, the overlay's notes on its symbols, and the review's
 * open findings and hints placed on it. Also the symbols of each story, which bound what {@code submit_explanation}
 * keeps, and the overlay modules the stories touch, whose commits are recorded with the explanation.
 *
 * <p>Reads the index, the overlay and the findings, and tolerates each being absent: a symbol the index does not hold
 * has no signature and no hunks, and an index that fails leaves the context without them rather than failing the
 * explanation. Bounds are the run directory builder's: everything is passed, and it cuts and counts.
 */
public final class ExplainInputs {
    /** The statuses of a finding still open. */
    static final Set<FindingStatus> OPEN = EnumSet.of(FindingStatus.DRAFT, FindingStatus.OPEN, FindingStatus.REGRESSED);

    private static final System.Logger log = System.getLogger(ExplainInputs.class.getName());

    /**
     * What one explanation receives.
     *
     * @param stories the context's stories
     * @param symbols each story's id with the symbol ids of its tree, for the scope
     * @param modules the overlay modules the stories' files belong to, sorted
     */
    public record Inputs(List<ExplainSpec.Story> stories, Map<String, Set<String>> symbols, List<String> modules) {
        public Inputs {
            stories = List.copyOf(stories);
            symbols = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(symbols));
            modules = List.copyOf(modules);
        }
    }

    /** What the inputs are read from. */
    public record Sources(
            CodeFacts codeFacts,
            AnchorService anchors,
            ExplainOverlay overlay,
            ExplainHints hints,
            List<FindingView> findings) {
        public Sources {
            findings = List.copyOf(findings);
        }
    }

    private ExplainInputs() {}

    public static Inputs of(Plan plan, CommitSha mergeBase, PrDiff diff, Sources sources) {
        CommitSha head = plan.head();
        Map<String, ReviewUnit> units = new LinkedHashMap<>();
        plan.units().forEach(u -> units.put(u.id(), u));
        Map<FindingKey, Anchor> placed = placed(head, mergeBase, sources);
        List<ExplainHints.Hint> hints = sources.hints().of(plan.pr(), head);

        List<ExplainSpec.Story> stories = new ArrayList<>();
        Map<String, Set<String>> symbols = new LinkedHashMap<>();
        Set<String> modules = new TreeSet<>();
        for (Story story : plan.stories()) {
            List<ExplainSpec.Node> nodes = new ArrayList<>();
            Set<String> storySymbols = new LinkedHashSet<>();
            Map<String, SymbolSpan> spans = new LinkedHashMap<>();
            int[] depth = new int[story.tree().size()];
            for (StoryNode node : story.tree()) {
                depth[node.index()] =
                        node.parent().isPresent() ? depth[node.parent().getAsInt()] + 1 : 0;
                Optional<SymbolFact> fact = node.symbol().flatMap(s -> fact(sources.codeFacts(), head, s));
                fact.ifPresent(f -> spans.put(
                        f.id().value(),
                        new SymbolSpan(
                                f.location().path(),
                                f.location().lines().start(),
                                f.location().lines().end())));
                node.symbol().ifPresent(s -> storySymbols.add(s.value()));
                nodes.add(new ExplainSpec.Node(
                        depth[node.index()],
                        node.symbol().map(SymbolId::value),
                        node.label(),
                        fact.map(SymbolFact::signature),
                        node.changed(),
                        node.changeKinds(),
                        node.changed() ? fact.map(f -> hunks(diff, f)).orElse(List.of()) : List.of(),
                        node.symbol()
                                .map(s -> overlay(sources.overlay(), s, head))
                                .orElse(List.of())));
            }
            Set<RepoPath> paths = new LinkedHashSet<>(story.files());
            for (String unit : story.units()) {
                Optional.ofNullable(units.get(unit)).ifPresent(u -> paths.addAll(u.paths()));
            }
            spans.values().forEach(s -> paths.add(s.path()));
            for (RepoPath path : paths) {
                sources.overlay().moduleOf(path).ifPresent(modules::add);
            }
            stories.add(new ExplainSpec.Story(
                    story.id(),
                    story.kind().name(),
                    story.title(),
                    nodes,
                    story.notes(),
                    review(story, spans, paths, placed, sources.findings(), hints)));
            symbols.put(story.id(), storySymbols);
        }
        return new Inputs(stories, symbols, List.copyOf(modules));
    }

    private record SymbolSpan(RepoPath path, int start, int end) {
        boolean holds(Anchor anchor) {
            return anchor.side() == Side.HEAD
                    && anchor.path().equals(path)
                    && anchor.lines().start() <= end
                    && anchor.lines().end() >= start;
        }
    }

    private static Optional<SymbolFact> fact(CodeFacts facts, CommitSha head, SymbolId symbol) {
        try {
            return facts.symbol(head, symbol);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "No index answer for " + symbol.value() + " at " + head.hex(), e);
            return Optional.empty();
        }
    }

    /** The hunks of the symbol's file whose head lines overlap the symbol's. */
    static List<ExplainSpec.Hunk> hunks(PrDiff diff, SymbolFact symbol) {
        RepoPath path = symbol.location().path();
        int start = symbol.location().lines().start();
        int end = symbol.location().lines().end();
        List<ExplainSpec.Hunk> out = new ArrayList<>();
        for (FileDiff file : diff.files()) {
            if (file.binary() || file.headPath().filter(path::equals).isEmpty()) {
                continue;
            }
            for (Hunk hunk : file.hunks()) {
                int hunkEnd = hunk.headStart() + Math.max(hunk.headCount(), 1) - 1;
                if (hunk.headStart() > end || hunkEnd < start) {
                    continue;
                }
                List<String> lines = new ArrayList<>();
                for (DiffLine line : hunk.lines()) {
                    String mark = switch (line.kind()) {
                        case ADDED -> "+";
                        case REMOVED -> "-";
                        case CONTEXT -> " ";
                    };
                    lines.add(mark + line.text());
                }
                out.add(new ExplainSpec.Hunk(path.value(), hunk.header(), lines));
            }
        }
        return out;
    }

    private static List<ExplainSpec.OverlayItem> overlay(ExplainOverlay overlay, SymbolId symbol, CommitSha head) {
        List<OverlayNote> notes;
        try {
            notes = overlay.forSymbol(symbol, head);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "No overlay answer for " + symbol.value(), e);
            return List.of();
        }
        return notes.stream()
                .map(n -> new ExplainSpec.OverlayItem(n.module(), n.kind(), n.text(), n.stale()))
                .toList();
    }

    /**
     * The story's open findings and hints. A finding sits on the node whose symbol holds its primary anchor at the
     * head, or elsewhere in the story when its anchor is in one of the story's files. A hint sits elsewhere in each
     * story that holds the unit it names.
     */
    private static List<ExplainSpec.ReviewItem> review(
            Story story,
            Map<String, SymbolSpan> spans,
            Set<RepoPath> paths,
            Map<FindingKey, Anchor> placed,
            List<FindingView> findings,
            List<ExplainHints.Hint> hints) {
        List<ExplainSpec.ReviewItem> items = new ArrayList<>();
        for (FindingView finding : findings) {
            Anchor anchor = placed.get(finding.key());
            if (anchor == null) {
                continue;
            }
            Optional<String> symbol = spans.entrySet().stream()
                    .filter(e -> e.getValue().holds(anchor))
                    .map(Map.Entry::getKey)
                    .findFirst();
            if (symbol.isEmpty() && !paths.contains(anchor.path())) {
                continue;
            }
            String label = finding.fileId().map(Object::toString).orElse("draft") + " " + finding.severity();
            items.add(new ExplainSpec.ReviewItem("finding", label, symbol, finding.title()));
        }
        for (ExplainHints.Hint hint : hints) {
            if (hint.unit().filter(story.units()::contains).isPresent()) {
                items.add(new ExplainSpec.ReviewItem(
                        "hint", hint.kind().toLowerCase(java.util.Locale.ROOT), Optional.empty(), hint.text()));
            }
        }
        return items;
    }

    /** Each open finding's primary anchor carried to the head, when it can be: {@code LOST} ones sit nowhere. */
    private static Map<FindingKey, Anchor> placed(CommitSha head, CommitSha mergeBase, Sources sources) {
        Map<FindingKey, Anchor> placed = new LinkedHashMap<>();
        Map<FindingKey, List<Anchor>> toCarry = new LinkedHashMap<>();
        for (FindingView finding : sources.findings()) {
            if (!OPEN.contains(finding.status())) {
                continue;
            }
            Optional<Anchor> anchor = finding.anchors().stream()
                    .filter(a -> a.role() == AnchorRole.PRIMARY && a.side() == Side.HEAD)
                    .findFirst();
            if (anchor.isEmpty()) {
                continue;
            }
            if (anchor.get().commit().equals(head)) {
                placed.put(finding.key(), anchor.get());
            } else {
                toCarry.put(finding.key(), List.of(anchor.get()));
            }
        }
        if (!toCarry.isEmpty()) {
            try {
                sources.anchors()
                        .remapAll(toCarry, new Heads(head, mergeBase))
                        .forEach((key, carried) -> carried.stream()
                                .findFirst()
                                .flatMap(RemappedAnchor::after)
                                .map(DerivedAnchor::anchor)
                                .ifPresent(a -> placed.put(key, a)));
            } catch (RuntimeException e) {
                log.log(System.Logger.Level.WARNING, "Could not carry the findings' anchors to " + head.hex(), e);
            }
        }
        return placed;
    }
}
