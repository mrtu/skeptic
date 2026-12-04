package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * IDE-like queries over {@link CodeFacts} (DESIGN §9.4), used by the REST API, MCP tools and analysis.
 *
 * <p>Implementation: {@code graph}. Fake: {@code StubCodeIntel}. Contract: {@code CodeIntelContract},
 * run against {@code graph} over {@code InMemoryCodeFacts}.
 */
public interface CodeIntel {
    /** The declaration of the symbol used or declared at the position. Columns are 1-based. */
    Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column);

    Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column);

    /** Every reference to the symbol, sorted by path then line. */
    List<ReferenceFact> references(CommitSha commit, SymbolId symbol);

    /**
     * Callers breadth first up to {@code depth}, stopping at entry points. A call to {@code T.m} counts as
     * a possible call to every netspring override of {@code m} below {@code T}, with {@code via = T.m} and
     * confidence {@code DISPATCH}. Each caller appears once, at its smallest depth.
     */
    List<CallSite> callers(CommitSha commit, SymbolId symbol, int depth);

    /** Direct callees, including method references, in source order. */
    List<CallSite> callees(CommitSha commit, SymbolId symbol);

    /** Overrides in both directions: what the symbol overrides and every transitive override of it. */
    List<SymbolFact> overrides(CommitSha commit, SymbolId symbol);

    /** One shortest path per reachable entry point, searching callers up to {@code maxDepth}. */
    List<EntryPath> pathsToEntryPoints(CommitSha commit, SymbolId symbol, int maxDepth);

    /**
     * Edges added and removed between two commits. With a symbol, only edges from or to that symbol.
     */
    GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol);
}
