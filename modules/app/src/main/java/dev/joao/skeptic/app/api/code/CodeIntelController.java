package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.app.api.code.CodeJson.CallSiteJson;
import dev.joao.skeptic.app.api.code.CodeJson.CallSitesJson;
import dev.joao.skeptic.app.api.code.CodeJson.DefinitionJson;
import dev.joao.skeptic.app.api.code.CodeJson.EdgeJson;
import dev.joao.skeptic.app.api.code.CodeJson.EntryPathJson;
import dev.joao.skeptic.app.api.code.CodeJson.EntryPathsJson;
import dev.joao.skeptic.app.api.code.CodeJson.GraphDiffJson;
import dev.joao.skeptic.app.api.code.CodeJson.HoverJson;
import dev.joao.skeptic.app.api.code.CodeJson.HoverResultJson;
import dev.joao.skeptic.app.api.code.CodeJson.IndexStateJson;
import dev.joao.skeptic.app.api.code.CodeJson.OverridesJson;
import dev.joao.skeptic.app.api.code.CodeJson.ReferenceJson;
import dev.joao.skeptic.app.api.code.CodeJson.ReferencesJson;
import dev.joao.skeptic.app.api.code.CodeJson.SymbolJson;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.GraphLimits;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The code intelligence endpoints behind the editor's providers (DESIGN §11.3, §13): definition, hover, references,
 * callers, callees, overrides, entry paths and graph diff.
 *
 * <p>The browser is untrusted, so every endpoint reads only commits a synced PR pinned, as {@code /file} does, and a
 * position's path must stay inside the repository. Every answer carries the commit's index state: while it is not
 * {@code READY} the endpoints read nothing else and say so, so "not indexed" never reads as "nothing found". Lists
 * cut at a limit say {@code truncated}, call sites keep their confidence and "via" marks, and an empty caller or path
 * search comes with the reasons it may be wrong. A symbol the ready index neither declares nor sees used is a 404.
 */
@RestController
@RequestMapping(path = "/api/code/{sha}", produces = MediaType.APPLICATION_JSON_VALUE)
public class CodeIntelController {

    static final int DEFAULT_CALLER_DEPTH = 3;
    static final int MAX_CALLER_DEPTH = 8;
    static final int DEFAULT_PATH_DEPTH = 8;
    static final int MAX_PATH_DEPTH = 12;

    /** The longest symbol id a query may give, as the MCP tools accept. */
    static final int MAX_SYMBOL_LENGTH = 2048;

    private final PrHeads heads;
    private final CodeIntel intel;
    private final CodeFacts facts;
    private final int maxResults;

    public CodeIntelController(PrHeads heads, CodeIntel intel, CodeFacts facts, GraphLimits limits) {
        this.heads = heads;
        this.intel = intel;
        this.facts = facts;
        this.maxResults = limits.maxResults();
    }

    @GetMapping("/definition")
    public DefinitionJson definition(
            @PathVariable("sha") String sha,
            @RequestParam("path") String path,
            @RequestParam("line") int line,
            @RequestParam("col") int col) {
        Position at = position(sha, path, line, col);
        IndexStateJson index = index(at.commit());
        if (!index.ready()) {
            return new DefinitionJson(index, Optional.empty());
        }
        return new DefinitionJson(
                index, intel.definition(at.commit(), at.path(), line, col).map(SymbolJson::of));
    }

    @GetMapping("/hover")
    public HoverResultJson hover(
            @PathVariable("sha") String sha,
            @RequestParam("path") String path,
            @RequestParam("line") int line,
            @RequestParam("col") int col) {
        Position at = position(sha, path, line, col);
        IndexStateJson index = index(at.commit());
        if (!index.ready()) {
            return new HoverResultJson(index, Optional.empty());
        }
        return new HoverResultJson(
                index, intel.hover(at.commit(), at.path(), line, col).map(HoverJson::of));
    }

    /**
     * References to the target of the reference under the cursor, else to the innermost declaration around it. A
     * library method has no declaration in the index, so its use site is what names it.
     */
    @GetMapping("/references")
    public ReferencesJson references(
            @PathVariable("sha") String sha,
            @RequestParam("path") String path,
            @RequestParam("line") int line,
            @RequestParam("col") int col) {
        Position at = position(sha, path, line, col);
        IndexStateJson index = index(at.commit());
        if (!index.ready()) {
            return new ReferencesJson(index, Optional.empty(), List.of(), false);
        }
        Optional<SymbolId> symbol = facts.referenceAt(at.commit(), at.path(), line, col)
                .map(ReferenceFact::target)
                .or(() -> facts.symbolAt(at.commit(), at.path(), line, col));
        if (symbol.isEmpty()) {
            return new ReferencesJson(index, Optional.empty(), List.of(), false);
        }
        List<ReferenceFact> found = intel.references(at.commit(), symbol.get());
        return new ReferencesJson(
                index,
                symbol.map(SymbolId::value),
                found.stream().map(ReferenceJson::of).toList(),
                cut(found));
    }

    @GetMapping("/callers")
    public CallSitesJson callers(
            @PathVariable("sha") String sha,
            @RequestParam("symbol") String symbol,
            @RequestParam(name = "depth", required = false) Optional<Integer> depth) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        int searched = depth(depth, DEFAULT_CALLER_DEPTH, MAX_CALLER_DEPTH);
        Optional<IndexStatus> status = facts.status(commit);
        IndexStateJson index = IndexStateJson.of(commit, status);
        if (!index.ready()) {
            return new CallSitesJson(index, id.value(), List.of(), false, Optional.empty(), Optional.empty());
        }
        CallerResult found = intel.searchCallers(commit, id, searched);
        boolean declared = declared(commit, id);
        requireKnown(commit, id, declared || !found.sites().isEmpty());
        Map<SymbolId, EntryPointFact> entryPoints = found.sites().isEmpty() ? Map.of() : entryPoints(commit);
        List<CallSiteJson> sites = found.sites().stream()
                .map(site -> CallSiteJson.of(site, Optional.ofNullable(entryPoints.get(site.caller()))))
                .toList();
        return new CallSitesJson(
                index,
                id.value(),
                sites,
                found.truncated(),
                Optional.of(declared),
                sites.isEmpty() ? Optional.of(EmptyReasons.of(status)) : Optional.empty());
    }

    @GetMapping("/callees")
    public CallSitesJson callees(@PathVariable("sha") String sha, @RequestParam("symbol") String symbol) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        IndexStateJson index = index(commit);
        if (!index.ready()) {
            return new CallSitesJson(index, id.value(), List.of(), false, Optional.empty(), Optional.empty());
        }
        List<CallSite> found = intel.callees(commit, id);
        boolean declared = declared(commit, id);
        requireKnown(commit, id, declared || !found.isEmpty());
        return new CallSitesJson(
                index,
                id.value(),
                found.stream().map(s -> CallSiteJson.of(s, Optional.empty())).toList(),
                cut(found),
                Optional.of(declared),
                Optional.empty());
    }

    @GetMapping("/overrides")
    public OverridesJson overrides(@PathVariable("sha") String sha, @RequestParam("symbol") String symbol) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        IndexStateJson index = index(commit);
        if (!index.ready()) {
            return new OverridesJson(index, id.value(), List.of(), false);
        }
        List<SymbolFact> found = intel.overrides(commit, id);
        requireKnown(commit, id, !found.isEmpty() || declared(commit, id));
        return new OverridesJson(
                index, id.value(), found.stream().map(SymbolJson::of).toList(), cut(found));
    }

    @GetMapping("/entry-paths")
    public EntryPathsJson entryPaths(
            @PathVariable("sha") String sha,
            @RequestParam("symbol") String symbol,
            @RequestParam(name = "depth", required = false) Optional<Integer> depth) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        int searched = depth(depth, DEFAULT_PATH_DEPTH, MAX_PATH_DEPTH);
        Optional<IndexStatus> status = facts.status(commit);
        IndexStateJson index = IndexStateJson.of(commit, status);
        if (!index.ready()) {
            return new EntryPathsJson(index, id.value(), List.of(), false, Optional.empty());
        }
        PathResult found = intel.searchPaths(commit, id, searched);
        requireKnown(commit, id, !found.paths().isEmpty() || declared(commit, id));
        return new EntryPathsJson(
                index,
                id.value(),
                found.paths().stream().map(EntryPathJson::of).toList(),
                found.truncated(),
                found.paths().isEmpty() ? Optional.of(EmptyReasons.of(status)) : Optional.empty());
    }

    /** Edges added at {@code sha} relative to {@code base}, and removed. Both commits must be pinned. */
    @GetMapping("/graph-diff")
    public GraphDiffJson graphDiff(
            @PathVariable("sha") String sha,
            @RequestParam("base") String base,
            @RequestParam(name = "symbol", required = false) Optional<String> symbol) {
        CommitSha head = pinned(sha);
        CommitSha from = pinned(base);
        Optional<SymbolId> id = symbol.map(CodeIntelController::symbol);
        GraphDiff diff = intel.graphDiff(from, head, id);
        return new GraphDiffJson(
                index(head),
                index(from),
                diff.added().stream().sorted(EdgeJson.ORDER).map(EdgeJson::of).toList(),
                diff.removed().stream().sorted(EdgeJson.ORDER).map(EdgeJson::of).toList(),
                diff.truncated(),
                diff.notReady().stream().map(CommitSha::hex).sorted().toList());
    }

    /** A pinned commit and a path inside the repository, with a 1-based line and column. */
    private record Position(CommitSha commit, RepoPath path) {}

    private Position position(String sha, String path, int line, int col) {
        CommitSha commit = pinned(sha);
        RepoPath repoPath = PrHeads.repoPath(path);
        if (line < 1 || col < 1) {
            throw ApiProblems.badRequest("line and col are 1-based");
        }
        return new Position(commit, repoPath);
    }

    /** The commit, if a synced PR head pinned it (its head, merge-base or base tip), or a 404. */
    private CommitSha pinned(String sha) {
        return CodeController.pinned(heads, sha);
    }

    private IndexStateJson index(CommitSha commit) {
        return IndexStateJson.of(commit, facts.status(commit));
    }

    static SymbolId symbol(String symbol) {
        if (symbol.length() > MAX_SYMBOL_LENGTH) {
            throw ApiProblems.badRequest("A symbol id is at most " + MAX_SYMBOL_LENGTH + " characters");
        }
        try {
            return SymbolId.of(symbol);
        } catch (IllegalArgumentException e) {
            throw ApiProblems.badRequest("Not a symbol id");
        }
    }

    static int depth(Optional<Integer> depth, int fallback, int max) {
        int value = depth.orElse(fallback);
        if (value < 1 || value > max) {
            throw ApiProblems.badRequest("depth is 1 to " + max);
        }
        return value;
    }

    private boolean declared(CommitSha commit, SymbolId id) {
        return facts.symbol(commit, id).isPresent();
    }

    /**
     * A 404 for a symbol the index neither declares nor found anything for: an empty list would read as "nothing
     * calls it" for a typo or a symbol of another commit.
     */
    private static void requireKnown(CommitSha commit, SymbolId id, boolean known) {
        if (!known) {
            throw ApiProblems.notFound(
                    "No symbol " + id.simpleName() + " is declared at " + commit.shortHex() + " or used there");
        }
    }

    /** True when a list reached the result limit, so more may exist than it holds. */
    private boolean cut(List<?> found) {
        return found.size() >= maxResults;
    }

    /** The commit's entry points by symbol, the first of each, to mark callers that are entry points. */
    private Map<SymbolId, EntryPointFact> entryPoints(CommitSha commit) {
        Map<SymbolId, EntryPointFact> bySymbol = new HashMap<>();
        for (EntryPointFact fact : facts.entryPoints(commit)) {
            bySymbol.putIfAbsent(fact.symbol(), fact);
        }
        return bySymbol;
    }
}
