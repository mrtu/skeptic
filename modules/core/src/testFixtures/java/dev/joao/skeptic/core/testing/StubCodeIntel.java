package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceResult;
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
    private final Map<SymbolId, ReferenceResult> references = new HashMap<>();
    private final Map<SymbolId, CallerResult> callers = new HashMap<>();
    private final Map<SymbolId, CalleeResult> callees = new HashMap<>();
    private final Map<SymbolId, OverrideResult> overrides = new HashMap<>();
    private final Map<SymbolId, PathResult> paths = new HashMap<>();
    private final Map<SymbolId, CrossCutting> crossCutting = new HashMap<>();
    private GraphDiff graphDiff = new GraphDiff(Set.of(), Set.of());

    /**
     * Marks the symbol cross-cutting: its callers carry the marker, and its paths are none, with the marker, as
     * {@code GraphCodeIntel} answers (GRF-2).
     */
    public StubCodeIntel crossCutting(SymbolId symbol, CrossCutting marker) {
        crossCutting.put(symbol, marker);
        return this;
    }

    public StubCodeIntel definitionAt(RepoPath path, int line, SymbolFact fact) {
        definitions.put(path + ":" + line, fact);
        return this;
    }

    public StubCodeIntel references(SymbolId symbol, List<ReferenceFact> value) {
        return references(symbol, new ReferenceResult(value, false));
    }

    /** Canned references that may be marked truncated. */
    public StubCodeIntel references(SymbolId symbol, ReferenceResult value) {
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
        return callees(symbol, new CalleeResult(value, false));
    }

    /** Canned callees that may be marked truncated. */
    public StubCodeIntel callees(SymbolId symbol, CalleeResult value) {
        callees.put(symbol, value);
        return this;
    }

    public StubCodeIntel overrides(SymbolId symbol, List<SymbolFact> value) {
        return overrides(symbol, new OverrideResult(value, false));
    }

    /** Canned overrides that may be marked truncated. */
    public StubCodeIntel overrides(SymbolId symbol, OverrideResult value) {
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
    public ReferenceResult searchReferences(CommitSha commit, SymbolId symbol) {
        return references.getOrDefault(symbol, new ReferenceResult(List.of(), false));
    }

    @Override
    public CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth) {
        CallerResult canned = callers.getOrDefault(symbol, new CallerResult(List.of(), false));
        return new CallerResult(
                canned.sites().stream().filter(c -> c.depth() <= depth).toList(),
                canned.truncated(),
                Optional.ofNullable(crossCutting.get(symbol)).or(canned::crossCutting));
    }

    @Override
    public CalleeResult searchCallees(CommitSha commit, SymbolId symbol) {
        return callees.getOrDefault(symbol, new CalleeResult(List.of(), false));
    }

    @Override
    public OverrideResult searchOverrides(CommitSha commit, SymbolId symbol) {
        return overrides.getOrDefault(symbol, new OverrideResult(List.of(), false));
    }

    @Override
    public PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth) {
        PathResult canned = paths.getOrDefault(symbol, new PathResult(List.of(), false));
        CrossCutting marker = crossCutting.get(symbol);
        if (marker != null) {
            return new PathResult(
                    List.of(), false, canned.recordedKinds(), canned.testsFromAnnotations(), Optional.of(marker));
        }
        return canned;
    }

    @Override
    public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
        return graphDiff;
    }
}
