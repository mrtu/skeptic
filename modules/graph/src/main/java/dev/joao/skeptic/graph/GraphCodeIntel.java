package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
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
 * {@link CodeIntel} computed from {@link CodeFacts} on each call (DESIGN §9.4). Thread-safe if the facts are. The
 * only state is a small cache of the entry points of recent {@code READY} commits, checked against the commit's
 * status on every use.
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
 * limits bound the work as well as the output, and {@link #searchCallers}, {@link #searchPaths} and
 * {@link #graphDiff} say when they cut an answer short. A depth below 1 gives no callers. A path depth of 0 gives
 * only the symbol's own entry points, with no steps.
 */
public final class GraphCodeIntel implements CodeIntel {
    /** Commits whose entry points are kept. */
    private static final int CACHED_COMMITS = 16;

    private final CodeFacts facts;
    private final GraphLimits limits;
    private final Map<CommitSha, EntryPoints> entryPoints = new LinkedHashMap<>(CACHED_COMMITS, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<CommitSha, EntryPoints> eldest) {
            return size() > CACHED_COMMITS;
        }
    };

    public GraphCodeIntel(CodeFacts facts) {
        this(facts, GraphLimits.DEFAULT);
    }

    public GraphCodeIntel(CodeFacts facts, GraphLimits limits) {
        this.facts = facts;
        this.limits = limits;
    }

    @Override
    public Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column) {
        Optional<ReferenceFact> reference = facts.referenceAt(commit, path, line, column);
        if (reference.isPresent()) {
            return facts.symbol(commit, reference.get().target());
        }
        return facts.symbolAt(commit, path, line, column).flatMap(id -> facts.symbol(commit, id));
    }

    @Override
    public Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column) {
        return definition(commit, path, line, column).map(s -> new Hover(s, s.signature(), s.javadoc()));
    }

    @Override
    public List<ReferenceFact> references(CommitSha commit, SymbolId symbol) {
        return facts.referencesTo(commit, symbol).stream()
                .limit(limits.maxResults())
                .toList();
    }

    @Override
    public CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth) {
        CallGraph graph = new CallGraph(facts, commit);
        CallerSearch.Result search = CallerSearch.search(
                graph,
                symbol,
                Math.min(depth, limits.maxDepth()),
                entryPoints(commit).symbols(),
                limits.maxResults());
        return new CallerResult(search.sites(), search.truncated() || clamped(graph, depth, search));
    }

    @Override
    public List<CallSite> callees(CommitSha commit, SymbolId symbol) {
        CallGraph graph = new CallGraph(facts, commit);
        return facts.referencesFrom(commit, symbol).stream()
                .filter(r -> CallGraph.EDGE_KINDS.contains(r.kind()))
                .flatMap(r -> callees(graph, symbol, r))
                .limit(limits.maxResults())
                .toList();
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
    public List<SymbolFact> overrides(CommitSha commit, SymbolId symbol) {
        CallGraph graph = new CallGraph(facts, commit);
        return Stream.concat(graph.ancestors(symbol).stream(), graph.descendants(symbol).stream())
                .map(graph::symbol)
                .flatMap(Optional::stream)
                .distinct()
                .limit(limits.maxResults())
                .toList();
    }

    @Override
    public PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth) {
        if (maxDepth < 0) {
            return new PathResult(List.of(), false);
        }
        EntryPoints known = entryPoints(commit);
        CallGraph graph = new CallGraph(facts, commit);
        CallerSearch.Result search = CallerSearch.search(
                graph, symbol, Math.min(maxDepth, limits.maxDepth()), known.symbols(), limits.maxNodes());
        PathResult paths = EntryPaths.from(search, known.facts(), limits.maxResults());
        return new PathResult(paths.paths(), paths.truncated() || clamped(graph, maxDepth, search));
    }

    @Override
    public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        return EdgeDiff.between(facts, base, head, symbol, limits.maxResults(), limits.maxEdges());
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

    /** A commit's entry points, and their symbols for the searches. */
    private record EntryPoints(Optional<IndexStatus> status, List<EntryPointFact> facts, Set<SymbolId> symbols) {
        static final EntryPoints NONE = new EntryPoints(Optional.empty(), List.of(), Set.of());
    }

    /**
     * The entry points of a {@code READY} commit, cached while its status stays the same. A commit that is not
     * ready has no facts, so it has none, and it is never cached.
     */
    private EntryPoints entryPoints(CommitSha commit) {
        Optional<IndexStatus> status = facts.status(commit);
        if (status.filter(s -> s.state() == IndexStatus.State.READY).isEmpty()) {
            return EntryPoints.NONE;
        }
        synchronized (entryPoints) {
            EntryPoints cached = entryPoints.get(commit);
            if (cached != null && cached.status().equals(status)) {
                return cached;
            }
        }
        List<EntryPointFact> list = facts.entryPoints(commit);
        EntryPoints loaded = new EntryPoints(
                status, list, list.stream().map(EntryPointFact::symbol).collect(Collectors.toUnmodifiableSet()));
        synchronized (entryPoints) {
            entryPoints.put(commit, loaded);
        }
        return loaded;
    }
}
