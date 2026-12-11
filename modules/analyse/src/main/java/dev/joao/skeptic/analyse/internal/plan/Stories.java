package dev.joao.skeptic.analyse.internal.plan;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.Coverage;
import dev.joao.skeptic.analyse.impact.CrossCuttingReach;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.analyse.plan.OverlayFlow;
import dev.joao.skeptic.analyse.plan.PlannedUnit;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Explain mode's stories ({@code docs/design/explain-mode.md} §5, §7) from the impact and the ordered units, with no
 * further graph queries: one per entry point reached by changed code, one per cross-cutting symbol that is or runs
 * changed code, and one "not on any path" story per layer for the rest.
 */
public final class Stories {
    /** Unchanged calls in a row folded into one node when there are more than this many. */
    static final int FOLD_AFTER = 2;

    private Stories() {}

    /** A unit in plan order, as the stories need it. */
    public record Unit(String id, double risk, PlannedUnit.Kind kind, Units.Draft draft) {}

    /** The changed symbol a node stands for, with its unit. */
    private record Changed(String unit, double risk, Set<ChangeKind> kinds) {}

    /** A node of the merged paths, before folding. */
    private static final class Node {
        final SymbolId symbol;
        final Optional<EdgeProvenance> edge;
        Optional<SymbolId> via;
        boolean overlay;
        final Map<SymbolId, Node> children = new LinkedHashMap<>();

        Node(SymbolId symbol, Optional<EdgeProvenance> edge, Optional<SymbolId> via, boolean overlay) {
            this.symbol = symbol;
            this.edge = edge;
            this.via = via;
            this.overlay = overlay;
        }
    }

    /** One story while its paths are merged. */
    private static final class Acc {
        final Story.Kind kind;
        final Optional<EntryPointFact> entryPoint;
        final Optional<CrossCutting> marker;
        final Node root;
        boolean index;
        boolean overlay;
        final Set<String> notes = new LinkedHashSet<>();

        Acc(Story.Kind kind, Optional<EntryPointFact> entryPoint, Optional<CrossCutting> marker, SymbolId root) {
            this.kind = kind;
            this.entryPoint = entryPoint;
            this.marker = marker;
            this.root = new Node(root, Optional.empty(), Optional.empty(), false);
        }

        String title() {
            if (entryPoint.isPresent()) {
                return entryPoint.get().displayName();
            }
            CrossCutting m = marker.orElseThrow();
            return m.symbol().simpleName() + " " + new CrossCuttingReach(m, true, List.of()).summary();
        }
    }

    /**
     * The stories, in reading order: traced stories by risk (highest first), then title, then the symbol they start
     * from, then the "not on any path" stories by risk, then layer.
     *
     * @param units the plan's units in plan order
     * @param impact the impact the units were built from
     * @param flows curated overlay flows, merged before the index paths they cover
     */
    public static List<Story> of(List<Unit> units, ImpactReport impact, List<OverlayFlow> flows) {
        Map<SymbolId, Changed> changed = new HashMap<>();
        for (Unit u : units) {
            for (SymbolImpact s : u.draft().symbols()) {
                Changed c = new Changed(u.id(), u.risk(), s.symbol().kinds());
                s.symbol().headId().ifPresent(id -> changed.putIfAbsent(id, c));
            }
        }
        Map<String, Acc> stories = new LinkedHashMap<>();
        Set<String> indexEdges = new HashSet<>();
        for (SymbolImpact s : impact.impacts()) {
            // A tree is the head's: a removed symbol's paths are the merge-base's, so it is not on any of them
            if (s.symbol().headId().isPresent()) {
                indexPaths(s, stories, indexEdges);
            }
        }
        for (OverlayFlow flow : flows) {
            overlayPath(flow, changed, stories, indexEdges);
        }

        List<Story> traced = new ArrayList<>();
        Set<SymbolId> onPath = new HashSet<>();
        for (Acc acc : stories.values()) {
            Story story = build(acc, changed, units);
            if (!story.steps().isEmpty()) {
                traced.add(story);
                onPath.addAll(story.steps());
            }
        }
        for (SymbolImpact s : impact.impacts()) {
            Coverage c = s.entryPoints().coverage();
            if (c != Coverage.COMPLETE && onPath.contains(s.id())) {
                for (int i = 0; i < traced.size(); i++) {
                    Story t = traced.get(i);
                    if (t.steps().contains(s.id())) {
                        List<String> notes = new ArrayList<>(t.notes());
                        notes.add("entry points of " + s.id().simpleName() + " not searched completely ("
                                + c.name().toLowerCase(Locale.ROOT) + "): other flows may reach it");
                        traced.set(i, withNotes(t, notes));
                    }
                }
            }
        }
        traced.sort(Comparator.comparingDouble(Story::risk)
                .reversed()
                .thenComparing(Story::title)
                .thenComparing(t -> t.tree().isEmpty()
                        ? ""
                        : t.tree().getFirst().symbol().map(SymbolId::value).orElse("")));
        List<Story> rest = notOnPath(units, onPath);
        List<Story> all = new ArrayList<>(traced);
        all.addAll(rest);
        List<Story> numbered = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            Story s = all.get(i);
            numbered.add(new Story(
                    "S" + (i + 1),
                    i + 1,
                    s.kind(),
                    s.title(),
                    s.entryPoint(),
                    s.layer(),
                    s.source(),
                    s.steps(),
                    s.units(),
                    s.risk(),
                    s.tree(),
                    s.files(),
                    s.traced(),
                    s.notes()));
        }
        return numbered;
    }

    /** Adds the symbol's entry point paths and cross-cutting reach to their stories. */
    private static void indexPaths(SymbolImpact s, Map<String, Acc> stories, Set<String> indexEdges) {
        for (CallSite c : s.callers().items()) {
            indexEdges.add(c.caller().value() + ">" + c.callee().value());
        }
        for (CallSite c : s.callees().items()) {
            indexEdges.add(c.caller().value() + ">" + c.callee().value());
        }
        for (EntryPath p : s.entryPoints().items()) {
            EntryPointFact e = p.entryPoint();
            Acc acc = stories.computeIfAbsent(
                    "entry " + Risk.key(e),
                    k -> new Acc(Story.Kind.ENTRY_POINT, Optional.of(e), Optional.empty(), e.symbol()));
            acc.index = true;
            Node at = acc.root;
            SymbolId from = e.symbol();
            for (CallSite step : p.steps()) {
                indexEdges.add(from.value() + ">" + step.callee().value());
                at = child(at, step.callee(), provenance(step.confidence()), step.via(), false);
                from = step.callee();
            }
        }
        if (s.crossCutting().isPresent()) {
            CrossCuttingReach reach = s.crossCutting().get();
            CrossCutting m = reach.marker();
            Acc acc = stories.computeIfAbsent(
                    "wraps " + m.symbol().value(),
                    k -> new Acc(Story.Kind.CROSS_CUTTING, Optional.empty(), Optional.of(m), m.symbol()));
            acc.index = true;
            if (!reach.self()) {
                Node at = acc.root;
                for (CallSite step : reach.steps()) {
                    at = child(at, step.callee(), provenance(step.confidence()), step.via(), false);
                }
                if (!at.symbol.equals(s.id())) {
                    EdgeProvenance edge = s.callers().items().stream()
                            .filter(c -> c.depth() == 1)
                            .findFirst()
                            .map(c -> provenance(c.confidence()))
                            .orElse(EdgeProvenance.RESOLVED);
                    child(at, s.id(), edge, Optional.empty(), false);
                }
            }
        }
    }

    /** Adds an overlay flow that holds changed code, marking the nodes and edges the index does not confirm. */
    private static void overlayPath(
            OverlayFlow flow, Map<SymbolId, Changed> changed, Map<String, Acc> stories, Set<String> indexEdges) {
        EntryPointFact e = flow.entryPoint();
        boolean holdsChange =
                changed.containsKey(e.symbol()) || flow.steps().stream().anyMatch(changed::containsKey);
        if (!holdsChange) {
            return;
        }
        Acc acc = stories.computeIfAbsent(
                "entry " + Risk.key(e),
                k -> new Acc(Story.Kind.ENTRY_POINT, Optional.of(e), Optional.empty(), e.symbol()));
        acc.overlay = true;
        acc.root.overlay = true;
        if (flow.stale()) {
            acc.notes.add("overlay flow " + quoted(flow.name()) + " is stale: its steps are checked against the index");
        }
        Node at = acc.root;
        SymbolId from = e.symbol();
        for (SymbolId step : flow.steps()) {
            boolean confirmed = indexEdges.contains(from.value() + ">" + step.value());
            Node next = at.children.get(step);
            if (next == null) {
                next = new Node(
                        step,
                        Optional.of(confirmed ? EdgeProvenance.RESOLVED : EdgeProvenance.OVERLAY),
                        Optional.empty(),
                        true);
                at.children.put(step, next);
            }
            next.overlay = true;
            at = next;
            from = step;
        }
    }

    private static Node child(Node at, SymbolId symbol, EdgeProvenance edge, Optional<SymbolId> via, boolean overlay) {
        Node next = at.children.get(symbol);
        if (next == null) {
            next = new Node(symbol, Optional.of(edge), via, overlay);
            at.children.put(symbol, next);
        }
        return next;
    }

    private static EdgeProvenance provenance(Confidence c) {
        return c == Confidence.NAME ? EdgeProvenance.BY_NAME : EdgeProvenance.RESOLVED;
    }

    /** The story of merged paths: sorted, folded and flattened. Its steps are empty when it holds no change. */
    private static Story build(Acc acc, Map<SymbolId, Changed> changed, List<Unit> units) {
        StorySource source = acc.overlay ? (acc.index ? StorySource.BOTH : StorySource.OVERLAY) : StorySource.INDEX;
        Map<Node, Double> risk = new HashMap<>();
        maxRisk(acc.root, changed, risk);
        List<StoryNode> tree = new ArrayList<>();
        StoryNode root = node(
                0,
                OptionalInt.empty(),
                acc.kind == Story.Kind.CROSS_CUTTING ? StoryNode.Kind.CROSS_CUTTING : StoryNode.Kind.ENTRY_POINT,
                acc.root,
                acc.kind == Story.Kind.CROSS_CUTTING
                        ? acc.title()
                        : acc.entryPoint.orElseThrow().displayName(),
                changed,
                acc.marker.map(m -> OptionalInt.of(m.wraps())).orElse(OptionalInt.empty()));
        tree.add(root);
        flatten(acc.root, 0, changed, risk, source, tree);
        List<SymbolId> steps = new ArrayList<>();
        Set<String> unitIds = new LinkedHashSet<>();
        for (StoryNode n : tree) {
            if (n.changed()
                    && n.symbol().isPresent()
                    && !steps.contains(n.symbol().get())) {
                steps.add(n.symbol().get());
                n.unit().ifPresent(unitIds::add);
            }
        }
        double max = units.stream()
                .filter(u -> unitIds.contains(u.id()))
                .mapToDouble(Unit::risk)
                .max()
                .orElse(0);
        return new Story(
                "S0",
                1,
                acc.kind,
                acc.title(),
                acc.entryPoint,
                Optional.empty(),
                source,
                steps,
                List.copyOf(unitIds),
                max,
                tree,
                List.of(),
                true,
                List.copyOf(acc.notes));
    }

    private static double maxRisk(Node node, Map<SymbolId, Changed> changed, Map<Node, Double> risk) {
        double max =
                Optional.ofNullable(changed.get(node.symbol)).map(Changed::risk).orElse(Double.NEGATIVE_INFINITY);
        for (Node c : node.children.values()) {
            max = Math.max(max, maxRisk(c, changed, risk));
        }
        risk.put(node, max);
        return max;
    }

    /** Appends the node's children in preorder, highest-risk branch first, folding long unchanged runs. */
    private static void flatten(
            Node node,
            int index,
            Map<SymbolId, Changed> changed,
            Map<Node, Double> risk,
            StorySource source,
            List<StoryNode> tree) {
        List<Node> children = new ArrayList<>(node.children.values());
        Comparator<Node> order = Comparator.comparingDouble((Node n) -> risk.getOrDefault(n, 0.0))
                .reversed()
                .thenComparing(n -> n.symbol);
        if (source == StorySource.BOTH) {
            order = Comparator.comparing((Node n) -> !n.overlay).thenComparing(order);
        }
        children.sort(order);
        for (Node child : children) {
            List<Node> run = new ArrayList<>();
            Node at = child;
            while (!changed.containsKey(at.symbol)) {
                run.add(at);
                if (at.children.size() != 1) {
                    break;
                }
                Node next = at.children.values().iterator().next();
                if (changed.containsKey(next.symbol)) {
                    break;
                }
                at = next;
            }
            if (run.size() > FOLD_AFTER) {
                Node last = run.getLast();
                EdgeProvenance weakest = run.stream()
                        .map(n -> n.edge.orElse(EdgeProvenance.RESOLVED))
                        .max(Comparator.comparingInt(Stories::weakness))
                        .orElse(EdgeProvenance.RESOLVED);
                int i = tree.size();
                tree.add(new StoryNode(
                        i,
                        OptionalInt.of(index),
                        StoryNode.Kind.FOLDED,
                        Optional.empty(),
                        run.size() + " calls",
                        false,
                        List.of(),
                        Optional.empty(),
                        Optional.of(weakest),
                        Optional.empty(),
                        run.stream().map(n -> n.symbol).toList(),
                        OptionalInt.empty(),
                        run.stream().allMatch(n -> n.overlay)));
                flatten(last, i, changed, risk, source, tree);
            } else {
                int i = tree.size();
                tree.add(node(
                        i,
                        OptionalInt.of(index),
                        StoryNode.Kind.CALL,
                        child,
                        child.symbol.simpleName(),
                        changed,
                        OptionalInt.empty()));
                flatten(child, i, changed, risk, source, tree);
            }
        }
    }

    private static int weakness(EdgeProvenance p) {
        return switch (p) {
            case RESOLVED -> 0;
            case BY_NAME -> 1;
            case OVERLAY -> 2;
        };
    }

    private static StoryNode node(
            int index,
            OptionalInt parent,
            StoryNode.Kind kind,
            Node n,
            String label,
            Map<SymbolId, Changed> changed,
            OptionalInt wraps) {
        Optional<Changed> c = Optional.ofNullable(changed.get(n.symbol));
        return new StoryNode(
                index,
                parent,
                kind,
                Optional.of(n.symbol),
                label,
                c.isPresent(),
                c.map(x -> kinds(x.kinds())).orElse(List.of()),
                c.map(Changed::unit),
                parent.isPresent() ? n.edge.or(() -> Optional.of(EdgeProvenance.RESOLVED)) : Optional.empty(),
                parent.isPresent() ? n.via : Optional.empty(),
                List.of(),
                wraps,
                n.overlay);
    }

    private static List<String> kinds(Set<ChangeKind> kinds) {
        return kinds.stream()
                .sorted()
                .map(k -> k.name().toLowerCase(Locale.ROOT))
                .toList();
    }

    /** One story per layer for the changed code no traced story holds, and for the files without a call graph. */
    private static List<Story> notOnPath(List<Unit> units, Set<SymbolId> onPath) {
        Map<String, List<Map.Entry<SymbolImpact, Unit>>> symbols = new LinkedHashMap<>();
        Map<String, List<Unit>> fileUnits = new LinkedHashMap<>();
        Map<String, Double> risk = new HashMap<>();
        for (Unit u : units) {
            String layer = u.draft().layer().name();
            if (u.kind() == PlannedUnit.Kind.FILES) {
                fileUnits.computeIfAbsent(layer, k -> new ArrayList<>()).add(u);
                risk.merge(layer, u.risk(), Math::max);
                continue;
            }
            for (SymbolImpact s : u.draft().symbols()) {
                if (!onPath.contains(s.id())) {
                    String l = s.symbol().layer().name();
                    symbols.computeIfAbsent(l, k -> new ArrayList<>()).add(Map.entry(s, u));
                    risk.merge(l, u.risk(), Math::max);
                }
            }
        }
        Set<String> layers = new LinkedHashSet<>(symbols.keySet());
        layers.addAll(fileUnits.keySet());
        List<Story> out = new ArrayList<>();
        for (String layer : layers) {
            List<StoryNode> tree = new ArrayList<>();
            List<SymbolId> steps = new ArrayList<>();
            Set<String> unitIds = new LinkedHashSet<>();
            List<String> notes = new ArrayList<>();
            int notTraced = 0;
            int removed = 0;
            for (Map.Entry<SymbolImpact, Unit> e : symbols.getOrDefault(layer, List.of())) {
                SymbolImpact s = e.getKey();
                Unit u = e.getValue();
                steps.add(s.id());
                unitIds.add(u.id());
                tree.add(new StoryNode(
                        tree.size(),
                        OptionalInt.empty(),
                        StoryNode.Kind.CALL,
                        Optional.of(s.id()),
                        s.id().simpleName(),
                        true,
                        kinds(s.symbol().kinds()),
                        Optional.of(u.id()),
                        Optional.empty(),
                        Optional.empty(),
                        List.of(),
                        OptionalInt.empty(),
                        false));
                if (s.symbol().headId().isEmpty()) {
                    removed++;
                } else if (!s.entryPoints().coverage().complete()) {
                    notTraced++;
                }
            }
            if (removed > 0) {
                notes.add(removed + " removed symbol" + (removed == 1 ? "" : "s")
                        + ": the tree is the head's, and they exist only at the merge-base");
            }
            if (notTraced > 0) {
                notes.add(notTraced + " symbol" + (notTraced == 1 ? " was" : "s were")
                        + " not searched completely for entry points: a flow may reach "
                        + (notTraced == 1 ? "it" : "them"));
            }
            List<RepoPath> files = new ArrayList<>();
            for (Unit u : fileUnits.getOrDefault(layer, List.of())) {
                unitIds.add(u.id());
                u.draft().files().forEach(f -> files.add(f.path()));
                tree.add(new StoryNode(
                        tree.size(),
                        OptionalInt.empty(),
                        StoryNode.Kind.FILES,
                        Optional.empty(),
                        u.draft().title(),
                        true,
                        u.draft().files().stream()
                                .map(f -> f.status().name().toLowerCase(Locale.ROOT))
                                .distinct()
                                .sorted()
                                .toList(),
                        Optional.of(u.id()),
                        Optional.empty(),
                        Optional.empty(),
                        List.of(),
                        OptionalInt.empty(),
                        false));
            }
            if (!files.isEmpty()) {
                notes.add("not traced: no call graph for " + files.size() + " changed file"
                        + (files.size() == 1 ? "" : "s") + " of this layer");
            }
            out.add(new Story(
                    "S0",
                    1,
                    Story.Kind.NOT_ON_PATH,
                    "Not on any path: " + layer,
                    Optional.empty(),
                    Optional.of(layer),
                    StorySource.INDEX,
                    steps,
                    List.copyOf(unitIds),
                    risk.getOrDefault(layer, 0.0),
                    tree,
                    files,
                    files.isEmpty() && notTraced == 0,
                    notes));
        }
        out.sort(Comparator.comparingDouble(Story::risk)
                .reversed()
                .thenComparing(s -> s.layer().orElse("")));
        return out;
    }

    private static Story withNotes(Story s, List<String> notes) {
        return new Story(
                s.id(),
                s.position(),
                s.kind(),
                s.title(),
                s.entryPoint(),
                s.layer(),
                s.source(),
                s.steps(),
                s.units(),
                s.risk(),
                s.tree(),
                s.files(),
                s.traced(),
                notes);
    }

    private static String quoted(String text) {
        return dev.joao.skeptic.analyse.internal.signals.Quote.of(text);
    }
}
