package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.app.api.code.CodeJson.CallSiteJson;
import dev.joao.skeptic.app.api.code.CodeJson.CallSitesJson;
import dev.joao.skeptic.app.api.code.CodeJson.CrossCuttingJson;
import dev.joao.skeptic.app.api.code.CodeJson.DefinitionJson;
import dev.joao.skeptic.app.api.code.CodeJson.EdgeJson;
import dev.joao.skeptic.app.api.code.CodeJson.EntryPathJson;
import dev.joao.skeptic.app.api.code.CodeJson.EntryPathsJson;
import dev.joao.skeptic.app.api.code.CodeJson.GraphDiffJson;
import dev.joao.skeptic.app.api.code.CodeJson.HoverJson;
import dev.joao.skeptic.app.api.code.CodeJson.HoverResultJson;
import dev.joao.skeptic.app.api.code.CodeJson.IndexStateJson;
import dev.joao.skeptic.app.api.code.CodeJson.OverlayNoteJson;
import dev.joao.skeptic.app.api.code.CodeJson.OverridesJson;
import dev.joao.skeptic.app.api.code.CodeJson.ReferenceJson;
import dev.joao.skeptic.app.api.code.CodeJson.ReferencesJson;
import dev.joao.skeptic.app.api.code.CodeJson.SymbolJson;
import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceResult;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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
 *
 * <p>Each request reads one {@link CodeFacts#snapshot}: the index state it answers with, the search and every lookup
 * around it, so a re-index or a prune landing mid-request can't turn a ready commit into a 404 (APP4-4). An index
 * whose read connections all stay busy answers 503 ({@link CodeProblems}), never an empty list.
 */
@Slf4j
@RestController
@RequestMapping(path = "/api/code/{sha}", produces = MediaType.APPLICATION_JSON_VALUE)
public class CodeIntelController {

    static final int DEFAULT_CALLER_DEPTH = 3;
    static final int MAX_CALLER_DEPTH = 8;
    static final int DEFAULT_PATH_DEPTH = 8;
    static final int MAX_PATH_DEPTH = 12;

    /** The longest symbol id a query may give, as the MCP tools accept. */
    static final int MAX_SYMBOL_LENGTH = 2048;

    /** The most overlay notes a definition or hover carries on its symbol. */
    static final int MAX_OVERLAY_NOTES = 20;

    private final PrHeads heads;
    private final CodeIntel intel;
    private final CodeFacts facts;
    private final Optional<OverlayQuery> overlay;

    public CodeIntelController(PrHeads heads, CodeIntel intel, CodeFacts facts, ObjectProvider<OverlayQuery> overlay) {
        this.heads = heads;
        this.intel = intel;
        this.facts = facts;
        this.overlay = Optional.ofNullable(overlay.getIfAvailable());
    }

    /**
     * The overlay's notes on {@code symbol} at the viewed commit, at most {@link #MAX_OVERLAY_NOTES}, each cut
     * ({@link OverlayNoteJson#MAX_TEXT}). Empty without an overlay, or when it can't be read: a hover never fails for
     * the overlay. Read after the index snapshot is released, so the reader's own index reads never wait on it.
     */
    private Optional<List<OverlayNoteJson>> overlayNotes(SymbolId symbol, CommitSha viewed) {
        if (overlay.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(overlay.get().forSymbol(symbol, viewed).stream()
                    .limit(MAX_OVERLAY_NOTES)
                    .map(OverlayNoteJson::of)
                    .toList());
        } catch (RuntimeException e) {
            log.warn("Overlay notes on {} at {} unavailable", symbol.value(), viewed.shortHex(), e);
            return Optional.empty();
        }
    }

    /** Runs {@code query} on one snapshot, handing it the snapshot's facts and the queries over them. */
    private <T> T read(BiFunction<CodeFacts, CodeIntel, T> query) {
        return facts.snapshot(f -> query.apply(f, intel.reading(f)));
    }

    @GetMapping("/definition")
    public DefinitionJson definition(
            @PathVariable("sha") String sha,
            @RequestParam("path") String path,
            @RequestParam("line") int line,
            @RequestParam("col") int col) {
        Position at = position(sha, path, line, col);
        DefinitionJson found = read((f, in) -> {
            IndexStateJson index = IndexStateJson.of(at.commit(), f.status(at.commit()));
            if (!index.ready()) {
                return new DefinitionJson(index, Optional.empty());
            }
            return new DefinitionJson(
                    index, in.definition(at.commit(), at.path(), line, col).map(SymbolJson::of));
        });
        if (found.symbol().isEmpty()) {
            return found;
        }
        SymbolJson symbol = found.symbol().get();
        return overlayNotes(SymbolId.of(symbol.id()), at.commit())
                .map(notes -> new DefinitionJson(found.index(), Optional.of(symbol.withOverlay(notes))))
                .orElse(found);
    }

    @GetMapping("/hover")
    public HoverResultJson hover(
            @PathVariable("sha") String sha,
            @RequestParam("path") String path,
            @RequestParam("line") int line,
            @RequestParam("col") int col) {
        Position at = position(sha, path, line, col);
        HoverResultJson found = read((f, in) -> {
            IndexStateJson index = IndexStateJson.of(at.commit(), f.status(at.commit()));
            if (!index.ready()) {
                return new HoverResultJson(index, Optional.empty());
            }
            return new HoverResultJson(
                    index, in.hover(at.commit(), at.path(), line, col).map(HoverJson::of));
        });
        if (found.hover().isEmpty()) {
            return found;
        }
        HoverJson hover = found.hover().get();
        return overlayNotes(SymbolId.of(hover.symbol().id()), at.commit())
                .map(notes -> new HoverResultJson(found.index(), Optional.of(hover.withOverlay(notes))))
                .orElse(found);
    }

    /**
     * References to the target of the reference under the cursor, else to the declaration whose name is under it
     * ({@link CodeIntel#target}). A library method has no declaration in the index, so its use site is what names
     * it. A position elsewhere in a body names nothing (APP4-5).
     */
    @GetMapping("/references")
    public ReferencesJson references(
            @PathVariable("sha") String sha,
            @RequestParam("path") String path,
            @RequestParam("line") int line,
            @RequestParam("col") int col) {
        Position at = position(sha, path, line, col);
        return read((f, in) -> {
            IndexStateJson index = IndexStateJson.of(at.commit(), f.status(at.commit()));
            if (!index.ready()) {
                return new ReferencesJson(index, Optional.empty(), List.of(), false);
            }
            Optional<SymbolId> symbol = in.target(at.commit(), at.path(), line, col);
            if (symbol.isEmpty()) {
                return new ReferencesJson(index, Optional.empty(), List.of(), false);
            }
            ReferenceResult found = in.searchReferences(at.commit(), symbol.get());
            return new ReferencesJson(
                    index,
                    symbol.map(SymbolId::value),
                    found.references().stream().map(ReferenceJson::of).toList(),
                    found.truncated());
        });
    }

    @GetMapping("/callers")
    public CallSitesJson callers(
            @PathVariable("sha") String sha,
            @RequestParam("symbol") String symbol,
            @RequestParam(name = "depth", required = false) Optional<Integer> depth) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        int searched = depth(depth, DEFAULT_CALLER_DEPTH, MAX_CALLER_DEPTH);
        return read((f, in) -> {
            Optional<IndexStatus> status = f.status(commit);
            IndexStateJson index = IndexStateJson.of(commit, status);
            if (!index.ready()) {
                return new CallSitesJson(index, id.value(), List.of(), false, Optional.empty(), Optional.empty());
            }
            CallerResult found = in.searchCallers(commit, id, searched);
            boolean declared = declared(f, commit, id);
            requireKnown(commit, id, declared || !found.sites().isEmpty() || referenced(f, commit, id));
            Map<SymbolId, EntryPointFact> entryPoints = found.sites().isEmpty() ? Map.of() : entryPoints(f, commit);
            List<CallSiteJson> sites = found.sites().stream()
                    .map(site -> CallSiteJson.of(site, Optional.ofNullable(entryPoints.get(site.caller()))))
                    .toList();
            return new CallSitesJson(
                    index,
                    id.value(),
                    sites,
                    found.truncated(),
                    Optional.of(declared),
                    sites.isEmpty() ? Optional.of(EmptyReasons.of(status)) : Optional.empty(),
                    found.crossCutting().map(CrossCuttingJson::of));
        });
    }

    /** The symbol's direct callees. A library or generated symbol the index sees used is known, its callees empty. */
    @GetMapping("/callees")
    public CallSitesJson callees(@PathVariable("sha") String sha, @RequestParam("symbol") String symbol) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        return read((f, in) -> {
            IndexStateJson index = IndexStateJson.of(commit, f.status(commit));
            if (!index.ready()) {
                return new CallSitesJson(index, id.value(), List.of(), false, Optional.empty(), Optional.empty());
            }
            CalleeResult found = in.searchCallees(commit, id);
            boolean declared = declared(f, commit, id);
            requireKnown(commit, id, declared || !found.sites().isEmpty() || referenced(f, commit, id));
            return new CallSitesJson(
                    index,
                    id.value(),
                    found.sites().stream()
                            .map(s -> CallSiteJson.of(s, Optional.empty()))
                            .toList(),
                    found.truncated(),
                    Optional.of(declared),
                    Optional.empty());
        });
    }

    @GetMapping("/overrides")
    public OverridesJson overrides(@PathVariable("sha") String sha, @RequestParam("symbol") String symbol) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        return read((f, in) -> {
            IndexStateJson index = IndexStateJson.of(commit, f.status(commit));
            if (!index.ready()) {
                return new OverridesJson(index, id.value(), List.of(), false);
            }
            OverrideResult found = in.searchOverrides(commit, id);
            requireKnown(commit, id, !found.overrides().isEmpty() || known(f, commit, id));
            return new OverridesJson(
                    index,
                    id.value(),
                    found.overrides().stream().map(SymbolJson::of).toList(),
                    found.truncated());
        });
    }

    /**
     * Paths to entry points, and the tests among them. Until IDX-2 the index records only {@code main} entry points,
     * so tests are the methods with a test annotation, as {@code tests_for} counts them, and the answer says what the
     * entry points cover ({@code entryPointKinds}, {@code testsFrom}, {@code coverageNotes}) (APP4-2).
     */
    @GetMapping("/entry-paths")
    public EntryPathsJson entryPaths(
            @PathVariable("sha") String sha,
            @RequestParam("symbol") String symbol,
            @RequestParam(name = "depth", required = false) Optional<Integer> depth) {
        CommitSha commit = pinned(sha);
        SymbolId id = symbol(symbol);
        int searched = depth(depth, DEFAULT_PATH_DEPTH, MAX_PATH_DEPTH);
        return read((f, in) -> {
            Optional<IndexStatus> status = f.status(commit);
            IndexStateJson index = IndexStateJson.of(commit, status);
            if (!index.ready()) {
                return EntryPathsJson.notReady(index, id.value());
            }
            PathResult found = in.searchPaths(commit, id, searched);
            requireKnown(commit, id, !found.paths().isEmpty() || known(f, commit, id));
            // The coverage notes go in coverageNotes only: the reasons for an empty answer do not repeat them (FIX-23)
            List<String> coverage = EmptyReasons.coverage(found);
            // A cross-cutting symbol has no paths by rule: it is counted, not traced, so no reasons for an empty list
            boolean counted = found.crossCutting()
                    .filter(marker -> marker.symbol().equals(id))
                    .isPresent();
            Optional<List<String>> reasons =
                    found.paths().isEmpty() && !counted ? Optional.of(EmptyReasons.of(status)) : Optional.empty();
            return new EntryPathsJson(
                    index,
                    id.value(),
                    found.paths().stream().map(EntryPathJson::of).toList(),
                    found.truncated(),
                    reasons,
                    Optional.of(found.recordedKinds().stream()
                            .map(Enum::name)
                            .sorted()
                            .toList()),
                    Optional.of(found.testsFromAnnotations() ? "TEST_ANNOTATIONS" : "ENTRY_POINTS"),
                    coverage.isEmpty() ? Optional.empty() : Optional.of(coverage),
                    found.crossCutting().map(CrossCuttingJson::of));
        });
    }

    /**
     * Edges added at {@code sha} relative to {@code base}, and removed. Both commits must be pinned. A symbol neither
     * commit declares or sees used is a 404, as on the other endpoints, not two empty lists (APP4-4).
     */
    @GetMapping("/graph-diff")
    public GraphDiffJson graphDiff(
            @PathVariable("sha") String sha,
            @RequestParam("base") String base,
            @RequestParam(name = "symbol", required = false) Optional<String> symbol) {
        CommitSha head = pinned(sha);
        CommitSha from = pinned(base);
        Optional<SymbolId> id = symbol.map(CodeIntelController::symbol);
        if (id.isEmpty()) {
            // The whole-commit diff first, on the root instance: a call of the same pair in progress is waited for
            // without holding a read connection, and the diff it keeps is answered in the snapshot below (F22-4)
            intel.graphDiff(from, head, Optional.empty());
        }
        return read((f, in) -> {
            IndexStateJson headIndex = IndexStateJson.of(head, f.status(head));
            IndexStateJson baseIndex = IndexStateJson.of(from, f.status(from));
            if (id.isPresent() && headIndex.ready() && baseIndex.ready()) {
                SymbolId s = id.get();
                if (!known(f, head, s) && !known(f, from, s)) {
                    throw ApiProblems.notFound("No symbol " + s.simpleName() + " is declared at " + head.shortHex()
                            + " or " + from.shortHex() + " or used there");
                }
            }
            GraphDiff diff = in.graphDiff(from, head, id);
            return new GraphDiffJson(
                    headIndex,
                    baseIndex,
                    diff.added().stream()
                            .sorted(EdgeJson.ORDER)
                            .map(EdgeJson::of)
                            .toList(),
                    diff.removed().stream()
                            .sorted(EdgeJson.ORDER)
                            .map(EdgeJson::of)
                            .toList(),
                    diff.truncated(),
                    diff.notReady().stream().map(CommitSha::hex).sorted().toList());
        });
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

    private static boolean declared(CodeFacts f, CommitSha commit, SymbolId id) {
        return f.symbol(commit, id).isPresent();
    }

    /** True when the index recorded at least one use of the symbol, an {@code EXISTS} that sorts nothing. */
    private static boolean referenced(CodeFacts f, CommitSha commit, SymbolId id) {
        return f.isReferenced(commit, id);
    }

    /**
     * Known means declared or used (APP4-3): a library or generated symbol the index sees called is a real symbol with
     * no source here, not a typo.
     */
    private static boolean known(CodeFacts f, CommitSha commit, SymbolId id) {
        return declared(f, commit, id) || referenced(f, commit, id);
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

    /** The commit's entry points by symbol, the first of each, to mark callers that are entry points. */
    private static Map<SymbolId, EntryPointFact> entryPoints(CodeFacts f, CommitSha commit) {
        Map<SymbolId, EntryPointFact> bySymbol = new HashMap<>();
        for (EntryPointFact fact : f.entryPoints(commit)) {
            bySymbol.putIfAbsent(fact.symbol(), fact);
        }
        return bySymbol;
    }
}
