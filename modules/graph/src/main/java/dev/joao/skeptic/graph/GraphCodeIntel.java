package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.internal.diff.EdgeDiff;
import dev.joao.skeptic.graph.internal.paths.EntryPaths;
import dev.joao.skeptic.graph.internal.query.CallGraph;
import dev.joao.skeptic.graph.internal.query.CallerSearch;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * {@link CodeIntel} computed from {@link CodeFacts} on each call (DESIGN §9.4). Stateless and thread-safe if
 * the facts are.
 *
 * <ul>
 *   <li><b>Definition and hover</b> follow the reference under the cursor, or else take the innermost declaration
 *       around it. A reference whose target is not in the index (a JDK or library symbol, or an unresolved type)
 *       has no definition: it is not replaced by the declaration around it.
 *   <li><b>Callers</b> follow calls, constructor calls and method references. A call to {@code T.m} is also a
 *       possible call to every indexed override of {@code m} below {@code T}, with {@code via = T.m} and
 *       confidence {@code DISPATCH}, or {@code NAME} when the call itself was matched by name. A lambda's or
 *       anonymous class's caller is also its enclosing method, at the same depth. Entry points end the search.
 *   <li><b>Callees</b> are the call, method reference and containment references of the symbol itself, as the
 *       source states them, without dispatch expansion. Targets outside the index are listed as they are.
 *   <li><b>Overrides</b> are transitive in both directions and list only indexed methods.
 * </ul>
 *
 * <p>Depth is clamped to {@link GraphLimits#maxDepth()} and every list to {@link GraphLimits#maxResults()}. A
 * depth below 1 gives no callers. A path depth of 0 gives only the symbol's own entry points, with no steps.
 */
public final class GraphCodeIntel implements CodeIntel {
    private final CodeFacts facts;
    private final GraphLimits limits;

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
    public List<CallSite> callers(CommitSha commit, SymbolId symbol, int depth) {
        return CallerSearch.search(
                        new CallGraph(facts, commit),
                        symbol,
                        Math.min(depth, limits.maxDepth()),
                        entryPointSymbols(commit),
                        limits.maxResults())
                .sites();
    }

    @Override
    public List<CallSite> callees(CommitSha commit, SymbolId symbol) {
        return facts.referencesFrom(commit, symbol).stream()
                .filter(r -> CallGraph.EDGE_KINDS.contains(r.kind()))
                .map(r -> new CallSite(
                        symbol, r.target(), r.path(), r.line(), r.kind(), r.confidence(), Optional.empty(), 1))
                .limit(limits.maxResults())
                .toList();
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
    public List<EntryPath> pathsToEntryPoints(CommitSha commit, SymbolId symbol, int maxDepth) {
        if (maxDepth < 0) {
            return List.of();
        }
        List<EntryPointFact> entryPoints = facts.entryPoints(commit);
        Set<SymbolId> symbols =
                entryPoints.stream().map(EntryPointFact::symbol).collect(Collectors.toUnmodifiableSet());
        CallerSearch.Result search = CallerSearch.search(
                new CallGraph(facts, commit),
                symbol,
                Math.min(maxDepth, limits.maxDepth()),
                symbols,
                limits.maxNodes());
        return EntryPaths.from(search, entryPoints, limits.maxResults());
    }

    @Override
    public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        return EdgeDiff.between(facts, base, head, symbol);
    }

    private Set<SymbolId> entryPointSymbols(CommitSha commit) {
        return facts.entryPoints(commit).stream().map(EntryPointFact::symbol).collect(Collectors.toUnmodifiableSet());
    }
}
