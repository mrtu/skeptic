package dev.joao.skeptic.graph.internal.diff;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import dev.joao.skeptic.graph.internal.query.Deadline;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Call graph edges added and removed between two commits (DESIGN §9.4).
 *
 * <ul>
 *   <li>Edges are the {@link CallGraph#EDGE_KINDS} references without position, so moving a call within a method
 *       is not a change.
 *   <li>An edge from a lambda or from inside an anonymous class counts as from the nearest named member around it.
 *       Lambdas and anonymous classes are numbered in source order, so inserting one renumbers the rest, and
 *       their unchanged calls would otherwise read as removed and added.
 *   <li>A whole-commit diff asks the facts for the call graph kinds only, so type uses and field accesses are
 *       never read.
 *   <li>With a symbol, only its own edges (those of its lambdas and anonymous classes included) and the edges into
 *       it are read, never the whole commit.
 *   <li>The result holds at most {@code maxResults} edges, and a whole-commit diff reads at most {@code maxEdges}
 *       distinct edges. Either cut marks the diff truncated. A read cut short lists nothing, since a missing edge
 *       on one side would read as a change.
 *   <li>When either commit is not {@code READY} the diff names it and lists nothing.
 * </ul>
 */
public final class EdgeDiff {
    private static final Comparator<Edge> ORDER =
            Comparator.comparing(Edge::from).thenComparing(Edge::to).thenComparing(Edge::kind);

    /** A lambda's id: its member's id, then {@code $lambda<n>}. */
    private static final Pattern LAMBDA = Pattern.compile("(.+)\\$lambda\\d+");

    /** A type id up to its innermost anonymous class, such as {@code a.O$1} in {@code a.O$1$Inner}. */
    private static final Pattern ANONYMOUS = Pattern.compile("(.*\\$\\d+)(?:\\$[^#]*)?");

    private static final int BASE = 1;
    private static final int HEAD = 2;

    /**
     * The interrupt and the deadline are checked each time the count of edges offered is a multiple of this plus one:
     * offered, not distinct, so a commit whose edges repeat is checked all the same (wave M3b review, N20-2).
     */
    private static final int CHECK_EVERY = 1023;

    private EdgeDiff() {}

    public static GraphDiff between(
            CodeFacts facts, CommitSha base, CommitSha head, Optional<SymbolId> symbol, int maxResults, int maxEdges) {
        return between(facts, base, head, symbol, maxResults, maxEdges, Deadline.NONE);
    }

    /** The diff, cut and {@code truncated} once {@code deadline} passes (N20-2). */
    public static GraphDiff between(
            CodeFacts facts,
            CommitSha base,
            CommitSha head,
            Optional<SymbolId> symbol,
            int maxResults,
            int maxEdges,
            Deadline deadline) {
        Set<CommitSha> notReady = new LinkedHashSet<>();
        for (CommitSha commit : List.of(base, head)) {
            if (!ready(facts, commit)) {
                notReady.add(commit);
            }
        }
        if (!notReady.isEmpty()) {
            return new GraphDiff(Set.of(), Set.of(), false, notReady);
        }
        Marks seen = new Marks(maxEdges, deadline);
        boolean read = read(facts, base, symbol, BASE, seen) && read(facts, head, symbol, HEAD, seen);
        if (!read) {
            return new GraphDiff(Set.of(), Set.of(), true, Set.of());
        }
        List<Edge> added = changed(seen.sides, HEAD);
        List<Edge> removed = changed(seen.sides, BASE);
        int keepAdded = Math.min(added.size(), maxResults);
        int keepRemoved = Math.min(removed.size(), maxResults - keepAdded);
        return new GraphDiff(
                Set.copyOf(added.subList(0, keepAdded)),
                Set.copyOf(removed.subList(0, keepRemoved)),
                keepAdded + keepRemoved < added.size() + removed.size(),
                Set.of());
    }

    /** Edges seen only at the given side, sorted. */
    private static List<Edge> changed(Map<Edge, Integer> seen, int side) {
        return seen.entrySet().stream()
                .filter(e -> e.getValue() == side)
                .map(Map.Entry::getKey)
                .sorted(ORDER)
                .toList();
    }

    private static boolean ready(CodeFacts facts, CommitSha commit) {
        return facts.status(commit)
                .filter(s -> s.state() == IndexStatus.State.READY)
                .isPresent();
    }

    /** Marks the commit's edges in {@code seen}. False when it stopped at its edge limit or its deadline. */
    private static boolean read(CodeFacts facts, CommitSha commit, Optional<SymbolId> symbol, int side, Marks seen) {
        Attribution attribution = new Attribution(new CallGraph(facts, commit));
        if (symbol.isPresent()) {
            Optional<Set<Edge>> edges = symbolEdges(attribution, symbol.get(), seen.deadline);
            if (edges.isEmpty()) {
                return false;
            }
            for (Edge edge : edges.get()) {
                if (!seen.mark(edge, side)) {
                    return false;
                }
            }
            return true;
        }
        try (Stream<ReferenceFact> references = facts.references(commit, CallGraph.EDGE_KINDS)) {
            Iterator<ReferenceFact> edges = references.iterator();
            while (edges.hasNext()) {
                if (!seen.mark(attribution.edge(edges.next()), side)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The sides each edge was seen on, within the edge limit and the deadline. */
    private static final class Marks {
        final Map<Edge, Integer> sides = new HashMap<>();
        final int maxEdges;
        final Deadline deadline;
        long offered;

        Marks(int maxEdges, Deadline deadline) {
            this.maxEdges = maxEdges;
            this.deadline = deadline;
        }

        /** False when the edge limit is reached or the deadline passed. Throws on an interrupt. */
        boolean mark(Edge edge, int side) {
            if ((offered++ & CHECK_EVERY) == 0 && deadline.passed()) {
                return false;
            }
            Integer seen = sides.get(edge);
            if (seen == null) {
                if (sides.size() >= maxEdges) {
                    return false;
                }
                sides.put(edge, side);
            } else {
                sides.put(edge, seen | side);
            }
            return true;
        }
    }

    /**
     * The edges from {@code symbol}, its lambdas and its anonymous classes, and the edges into it, read through
     * {@code referencesFrom} and {@code referencesTo} only.
     */
    private static Optional<Set<Edge>> symbolEdges(Attribution attribution, SymbolId symbol, Deadline deadline) {
        CallGraph graph = attribution.graph;
        CodeFacts facts = attribution.graph.facts();
        CommitSha commit = graph.commit();
        Set<Edge> edges = new HashSet<>();
        Deque<SymbolId> work = new ArrayDeque<>(List.of(symbol));
        Set<SymbolId> visited = new HashSet<>();
        while (!work.isEmpty()) {
            // A check here too: a symbol with many lambdas and classes is read before any edge is marked (N20-2)
            if (deadline.passed()) {
                return Optional.empty();
            }
            SymbolId from = work.removeFirst();
            if (!visited.add(from)) {
                continue;
            }
            for (ReferenceFact ref : facts.referencesFrom(commit, from)) {
                if (!CallGraph.EDGE_KINDS.contains(ref.kind())) {
                    continue;
                }
                Edge edge = attribution.edge(ref);
                if (edge.from().equals(symbol)) {
                    edges.add(edge);
                }
                if (ref.kind() == ReferenceKind.CONTAINS_LAMBDA) {
                    work.addLast(ref.target());
                } else if (ref.kind() == ReferenceKind.CONTAINS_CLASS) {
                    graph.members(ref.target()).forEach(member -> work.addLast(member.id()));
                }
            }
        }
        for (ReferenceFact ref : facts.referencesTo(commit, symbol)) {
            if (CallGraph.EDGE_KINDS.contains(ref.kind())) {
                edges.add(attribution.edge(ref));
            }
        }
        return Optional.of(edges);
    }

    /** Names the source of each edge by the nearest named member, for one commit. */
    private static final class Attribution {
        private final CallGraph graph;
        private final Map<SymbolId, SymbolId> named = new HashMap<>();

        Attribution(CallGraph graph) {
            this.graph = graph;
        }

        Edge edge(ReferenceFact ref) {
            return new Edge(named(ref.from()), ref.target(), ref.kind());
        }

        /** {@code id} without its lambda suffix, and outside any anonymous class, by the enclosing chain. */
        SymbolId named(SymbolId id) {
            SymbolId cached = named.get(id);
            if (cached != null) {
                return cached;
            }
            SymbolId result = id;
            Set<SymbolId> seen = new HashSet<>();
            while (seen.add(result)) {
                Matcher lambda = LAMBDA.matcher(result.value());
                if (lambda.matches() && !result.isType()) {
                    result = SymbolId.of(lambda.group(1));
                    continue;
                }
                Matcher anonymous = ANONYMOUS.matcher(result.typeName());
                if (!anonymous.matches()) {
                    break;
                }
                Optional<SymbolId> outside = graph.symbol(SymbolId.of(anonymous.group(1)))
                        .filter(s -> s.kind() == SymbolKind.ANONYMOUS_CLASS)
                        .flatMap(SymbolFact::enclosing);
                if (outside.isEmpty()) {
                    break;
                }
                result = outside.get();
            }
            named.put(id, result);
            return result;
        }
    }
}
