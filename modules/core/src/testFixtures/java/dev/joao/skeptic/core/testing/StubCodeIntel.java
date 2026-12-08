package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A {@link CodeIntel} with canned answers keyed by symbol, ignoring commits and depth. For tests of
 * callers of {@code CodeIntel} (REST, MCP, analysis) that do not care how the answers are computed.
 */
public final class StubCodeIntel implements CodeIntel {
    private final Map<String, SymbolFact> definitions = new HashMap<>();
    private final Map<SymbolId, List<ReferenceFact>> references = new HashMap<>();
    private final Map<SymbolId, CallerResult> callers = new HashMap<>();
    private final Map<SymbolId, List<CallSite>> callees = new HashMap<>();
    private final Map<SymbolId, List<SymbolFact>> overrides = new HashMap<>();
    private final Map<SymbolId, PathResult> paths = new HashMap<>();
    private GraphDiff graphDiff = new GraphDiff(Set.of(), Set.of());

    public StubCodeIntel definitionAt(RepoPath path, int line, SymbolFact fact) {
        definitions.put(path + ":" + line, fact);
        return this;
    }

    public StubCodeIntel references(SymbolId symbol, List<ReferenceFact> value) {
        references.put(symbol, value);
        return this;
    }

    public StubCodeIntel callers(SymbolId symbol, List<CallSite> value) {
        return callers(symbol, new CallerResult(value, false));
    }

    /** Canned callers that may be marked truncated. */
    public StubCodeIntel callers(SymbolId symbol, CallerResult value) {
        callers.put(symbol, value);
        return this;
    }

    public StubCodeIntel callees(SymbolId symbol, List<CallSite> value) {
        callees.put(symbol, value);
        return this;
    }

    public StubCodeIntel overrides(SymbolId symbol, List<SymbolFact> value) {
        overrides.put(symbol, value);
        return this;
    }

    public StubCodeIntel paths(SymbolId symbol, List<EntryPath> value) {
        return paths(symbol, new PathResult(value, false));
    }

    /** Canned paths that may be marked truncated. */
    public StubCodeIntel paths(SymbolId symbol, PathResult value) {
        paths.put(symbol, value);
        return this;
    }

    public StubCodeIntel graphDiff(GraphDiff value) {
        graphDiff = value;
        return this;
    }

    @Override
    public Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column) {
        return Optional.ofNullable(definitions.get(path + ":" + line));
    }

    @Override
    public Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column) {
        return definition(commit, path, line, column).map(s -> new Hover(s, s.signature(), s.javadoc()));
    }

    @Override
    public List<ReferenceFact> references(CommitSha commit, SymbolId symbol) {
        return references.getOrDefault(symbol, List.of());
    }

    @Override
    public CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth) {
        CallerResult canned = callers.getOrDefault(symbol, new CallerResult(List.of(), false));
        return new CallerResult(
                canned.sites().stream().filter(c -> c.depth() <= depth).toList(), canned.truncated());
    }

    @Override
    public List<CallSite> callees(CommitSha commit, SymbolId symbol) {
        return callees.getOrDefault(symbol, List.of());
    }

    @Override
    public List<SymbolFact> overrides(CommitSha commit, SymbolId symbol) {
        return overrides.getOrDefault(symbol, List.of());
    }

    @Override
    public PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth) {
        return paths.getOrDefault(symbol, new PathResult(List.of(), false));
    }

    @Override
    public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        return graphDiff;
    }
}
