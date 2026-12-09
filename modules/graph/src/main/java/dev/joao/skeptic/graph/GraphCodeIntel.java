package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.ReferenceResult;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.diff.EdgeDiff;
import dev.joao.skeptic.graph.internal.paths.EntryPaths;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import dev.joao.skeptic.graph.internal.query.CallerSearch;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link CodeIntel} computed from {@link CodeFacts} on each call (DESIGN §9.4). Thread-safe if the facts are. Each
 * query runs inside one {@link CodeFacts#snapshot}, so a re-index swapped in or a commit pruned while it runs can't
 * make it read half a commit. The only state is two small caches, both checked against the commits' status (which
 * names the index run) on every use: the entry points of recent {@code READY} commits, and the last whole-commit
 * diff of recent (base, head) pairs.
 *
 * <ul>
 *   <li><b>Definition and hover</b> follow the reference under the cursor, or else take the innermost declaration
 *       around it. A reference whose target is not in the index (a JDK or library symbol, or an unresolved type)
 *       has no definition: it is not replaced by the declaration around it.
 *   <li><b>Callers</b> follow calls, super calls, constructor calls and method references. A call to {@code T.m}
 *       is also a possible call to every indexed override of {@code m} below {@code T}, with {@code via = T.m}
 *       and confidence {@code DISPATCH}, or {@code NAME} when the call itself was matched by name. A super call is
 *       bound statically and never expanded. A lambda's or anonymous class's caller is also its enclosing method,
 *       at the same depth. Entry points end the search.
 *   <li><b>Callees</b> are the call, method reference and containment references of the symbol itself, as the
 *       source states them, without dispatch expansion. An anonymous class it creates is listed as the class's
 *       methods, so the tree goes on through them. Targets outside the index are listed as they are.
 *   <li><b>Overrides</b> are transitive in both directions and list only indexed methods.
 * </ul>
 *
 * <p>Depth is clamped to {@link GraphLimits#maxDepth()} and every list to {@link GraphLimits#maxResults()}. The
 * limits bound the work as well as the output, and every {@code search} method and {@link #graphDiff} say when they
 * cut an answer short. A depth below 1 gives no callers. A path depth of 0 gives only the symbol's own entry points,
 * with no steps.
 */
public final class GraphCodeIntel implements CodeIntel {
    /** Commits whose entry points are kept. */
    private static final int CACHED_COMMITS = 16;

    /** (base, head) pairs whose last whole-commit diff is kept. */
    private static final int CACHED_DIFFS = 8;

    private final CodeFacts facts;
    private final GraphLimits limits;
    private final Map<CommitSha, EntryPoints> entryPoints = lru(CACHED_COMMITS);
    private final Map<DiffKey, KeptDiff> diffs = lru(CACHED_DIFFS);

    public GraphCodeIntel(CodeFacts facts) {
        this(facts, GraphLimits.DEFAULT);
    }

    public GraphCodeIntel(CodeFacts facts, GraphLimits limits) {
        this.facts = facts;
        this.limits = limits;
    }

    private static <K, V> Map<K, V> lru(int capacity) {
        return new LinkedHashMap<>(capacity, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > capacity;
            }
        };
    }

    @Override
    public Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column) {
        return facts.snapshot(f -> definition(f, commit, path, line, column));
    }

    private static Optional<SymbolFact> definition(CodeFacts f, CommitSha commit, RepoPath path, int line, int column) {
        Optional<ReferenceFact> reference = f.referenceAt(commit, path, line, column);
        if (reference.isPresent()) {
            return f.symbol(commit, reference.get().target());
        }
        return f.symbolAt(commit, path, line, column).flatMap(id -> f.symbol(commit, id));
    }

    @Override
    public Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column) {
        return facts.snapshot(
                f -> definition(f, commit, path, line, column).map(s -> new Hover(s, s.signature(), s.javadoc())));
    }

    @Override
    public ReferenceResult searchReferences(CommitSha commit, SymbolId symbol) {
        return facts.snapshot(f -> {
            List<ReferenceFact> all = f.referencesTo(commit, symbol);
            return new ReferenceResult(limited(all), cut(all));
        });
    }

    @Override
    public CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth) {
        return facts.snapshot(f -> {
            CallGraph graph = new CallGraph(f, commit);
            CallerSearch.Result search = CallerSearch.search(
                    graph,
                    symbol,
                    Math.min(depth, limits.maxDepth()),
                    entryPoints(f, commit).symbols(),
                    limits.maxResults());
            return new CallerResult(search.sites(), search.truncated() || clamped(graph, depth, search));
        });
    }

    @Override
    public CalleeResult searchCallees(CommitSha commit, SymbolId symbol) {
        return facts.snapshot(f -> {
            CallGraph graph = new CallGraph(f, commit);
            List<CallSite> found = f.referencesFrom(commit, symbol).stream()
                    .filter(r -> CallGraph.EDGE_KINDS.contains(r.kind()))
                    .flatMap(r -> callees(graph, symbol, r))
                    .limit(limits.maxResults() + 1L)
                    .toList();
            return new CalleeResult(limited(found), cut(found));
        });
    }

    /** The call site of one reference, or of each method of the anonymous class it creates. */
    private static Stream<CallSite> callees(CallGraph graph, SymbolId symbol, ReferenceFact r) {
        if (r.kind() == ReferenceKind.CONTAINS_CLASS) {
            List<SymbolId> methods = graph.members(r.target()).stream()
                    .filter(m -> m.kind() == SymbolKind.METHOD)
                    .map(SymbolFact::id)
                    .toList();
            if (!methods.isEmpty()) {
                return methods.stream().map(m -> site(symbol, m, r));
            }
        }
        return Stream.of(site(symbol, r.target(), r));
    }

    private static CallSite site(SymbolId caller, SymbolId callee, ReferenceFact r) {
        return new CallSite(caller, callee, r.path(), r.line(), r.kind(), r.confidence(), Optional.empty(), 1);
    }

    @Override
    public OverrideResult searchOverrides(CommitSha commit, SymbolId symbol) {
        return facts.snapshot(f -> {
            CallGraph graph = new CallGraph(f, commit);
            List<SymbolFact> found = Stream.concat(graph.ancestors(symbol).stream(), graph.descendants(symbol).stream())
                    .map(graph::symbol)
                    .flatMap(Optional::stream)
                    .distinct()
                    .limit(limits.maxResults() + 1L)
                    .toList();
            return new OverrideResult(limited(found), cut(found));
        });
    }

    @Override
    public PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth) {
        if (maxDepth < 0) {
            return new PathResult(List.of(), false);
        }
        return facts.snapshot(f -> {
            EntryPoints known = entryPoints(f, commit);
            CallGraph graph = new CallGraph(f, commit);
            CallerSearch.Result search = CallerSearch.search(
                    graph, symbol, Math.min(maxDepth, limits.maxDepth()), known.symbols(), limits.maxNodes());
            PathResult paths = EntryPaths.from(search, known.facts(), limits.maxResults());
            return new PathResult(paths.paths(), paths.truncated() || clamped(graph, maxDepth, search));
        });
    }

    /**
     * {@inheritDoc}
     *
     * <p>Both commits are read in one snapshot. The last whole-commit diff of each recent pair is kept and answered
     * again while both commits keep the index run it was read from.
     */
    @Override
    public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        return facts.snapshot(f -> {
            if (symbol.isPresent()) {
                return EdgeDiff.between(f, base, head, symbol, limits.maxResults(), limits.maxEdges());
            }
            DiffKey key = new DiffKey(base, head);
            Optional<IndexStatus> baseStatus = f.status(base);
            Optional<IndexStatus> headStatus = f.status(head);
            synchronized (diffs) {
                KeptDiff kept = diffs.get(key);
                if (kept != null
                        && kept.base().equals(baseStatus)
                        && kept.head().equals(headStatus)) {
                    return kept.diff();
                }
            }
            GraphDiff diff = EdgeDiff.between(f, base, head, symbol, limits.maxResults(), limits.maxEdges());
            if (diff.notReady().isEmpty()) {
                synchronized (diffs) {
                    diffs.put(key, new KeptDiff(baseStatus, headStatus, diff));
                }
            }
            return diff;
        });
    }

    /** The first {@code maxResults} of a list read one item past the limit. */
    private <T> List<T> limited(List<T> found) {
        return found.size() > limits.maxResults() ? found.subList(0, limits.maxResults()) : found;
    }

    /** True when a list read one item past the limit has that item, so the answer is cut. */
    private boolean cut(List<?> found) {
        return found.size() > limits.maxResults();
    }

    /**
     * True when the depth asked for was clamped and a caller at the last depth searched has callers of its own.
     * Checked only for a clamped search, at a cost of one lookup per caller at that depth.
     */
    private boolean clamped(CallGraph graph, int depth, CallerSearch.Result search) {
        int searched = limits.maxDepth();
        return depth > searched
                && search.frontier().stream()
                        .anyMatch(caller -> !graph.callsInto(caller, searched + 1)
                                        .isEmpty()
                                || !graph.containersOf(caller, searched + 1).isEmpty());
    }

    private record DiffKey(CommitSha base, CommitSha head) {}

    /** A whole-commit diff and the statuses of the runs it was read from. */
    private record KeptDiff(Optional<IndexStatus> base, Optional<IndexStatus> head, GraphDiff diff) {}

    /** A commit's entry points, and their symbols for the searches. */
    private record EntryPoints(Optional<IndexStatus> status, List<EntryPointFact> facts, Set<SymbolId> symbols) {
        static final EntryPoints NONE = new EntryPoints(Optional.empty(), List.of(), Set.of());
    }

    /**
     * The entry points of a {@code READY} commit, cached while its status stays the same. A commit that is not
     * ready has no facts, so it has none, and it is never cached.
     */
    private EntryPoints entryPoints(CodeFacts f, CommitSha commit) {
        Optional<IndexStatus> status = f.status(commit);
        if (status.filter(s -> s.state() == IndexStatus.State.READY).isEmpty()) {
            return EntryPoints.NONE;
        }
        synchronized (entryPoints) {
            EntryPoints cached = entryPoints.get(commit);
            if (cached != null && cached.status().equals(status)) {
                return cached;
            }
        }
        List<EntryPointFact> list = f.entryPoints(commit);
        EntryPoints loaded = new EntryPoints(
                status, list, list.stream().map(EntryPointFact::symbol).collect(Collectors.toUnmodifiableSet()));
        synchronized (entryPoints) {
            entryPoints.put(commit, loaded);
        }
        return loaded;
    }
}
