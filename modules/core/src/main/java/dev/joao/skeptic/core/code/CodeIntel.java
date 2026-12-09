package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * IDE-like queries over {@link CodeFacts} (DESIGN §9.4), used by the REST API, MCP tools and analysis.
 *
 * <p>Each query reads one snapshot of the facts ({@link CodeFacts#snapshot}), so a re-index or a prune that lands
 * while it runs can't make it read part of a commit. Every list is cut at a result limit, and the {@code search}
 * forms say when it was.
 *
 * <p>Implementation: {@code graph}. Fake: {@code StubCodeIntel}. Contract: {@code CodeIntelContract},
 * run against {@code graph} over {@code InMemoryCodeFacts}.
 */
public interface CodeIntel {
    /**
     * These queries over the given facts, typically the ones a {@link CodeFacts#snapshot} hands its query, so a
     * caller reads its own facts and these queries in one snapshot: an index state, a search and a lookup that can't
     * disagree. Caches are shared with this instance.
     *
     * <p>The default answers this instance, for implementations that do not read {@link CodeFacts}.
     */
    default CodeIntel reading(CodeFacts facts) {
        return this;
    }

    /**
     * The declaration of the symbol used at the position, or declared there when the position is on the
     * declaration's name ({@link SymbolFact#namePosition()}). A position elsewhere inside a body (a local, a keyword,
     * a parameter) has none: it never answers the enclosing method. Columns are 1-based.
     */
    Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column);

    /**
     * The id of the symbol used or declared at the position, by the rule of {@link #definition}, also when it is
     * declared outside the index (a JDK or library method), so its references can still be listed.
     */
    default Optional<SymbolId> target(CommitSha commit, RepoPath path, int line, int column) {
        return definition(commit, path, line, column).map(SymbolFact::id);
    }

    Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column);

    /** Every reference to the symbol, sorted by path then line, up to the result limit. */
    default List<ReferenceFact> references(CommitSha commit, SymbolId symbol) {
        return searchReferences(commit, symbol).references();
    }

    /** {@link #references}, and whether the list was cut at its result limit. */
    ReferenceResult searchReferences(CommitSha commit, SymbolId symbol);

    /**
     * Callers breadth first up to {@code depth}, stopping at entry points. A call to {@code T.m} counts as
     * a possible call to every netspring override of {@code m} below {@code T}, with {@code via = T.m} and
     * confidence {@code DISPATCH}. A {@code SUPER_CALL} is never expanded. Each caller appears once, at its smallest
     * depth.
     */
    default List<CallSite> callers(CommitSha commit, SymbolId symbol, int depth) {
        return searchCallers(commit, symbol, depth).sites();
    }

    /** {@link #callers}, and whether the search stopped at its result limit before finding every caller. */
    CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth);

    /** Direct callees, including method references, in source order, up to the result limit. */
    default List<CallSite> callees(CommitSha commit, SymbolId symbol) {
        return searchCallees(commit, symbol).sites();
    }

    /** {@link #callees}, and whether the list was cut at its result limit. */
    CalleeResult searchCallees(CommitSha commit, SymbolId symbol);

    /**
     * Overrides in both directions: what the symbol overrides and every transitive override of it, up to the result
     * limit.
     */
    default List<SymbolFact> overrides(CommitSha commit, SymbolId symbol) {
        return searchOverrides(commit, symbol).overrides();
    }

    /** {@link #overrides}, and whether the list was cut at its result limit. */
    OverrideResult searchOverrides(CommitSha commit, SymbolId symbol);

    /** One shortest path per reachable entry point, searching callers up to {@code maxDepth}. */
    default List<EntryPath> pathsToEntryPoints(CommitSha commit, SymbolId symbol, int maxDepth) {
        return searchPaths(commit, symbol, maxDepth).paths();
    }

    /** {@link #pathsToEntryPoints}, and whether the search stopped at a limit before it was exhaustive. */
    PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth);

    /**
     * Edges added and removed between two commits. With a symbol, only edges from or to that symbol. An edge from
     * a lambda or an anonymous class counts as from the nearest named method around it, so inserting a lambda
     * does not renumber unchanged edges. When either commit is not {@code READY} the sets are empty and
     * {@link GraphDiff#notReady} names it.
     */
    GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol);
}
