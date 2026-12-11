package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code paths_to_entry_points(symbol, maxDepth?, side?)}: one shortest path per entry point reaching the symbol.
 * Each step is a call site, from the entry point downwards, with its confidence and "via" marks.
 */
public final class PathsHandler implements ToolHandler {
    static final int DEFAULT_MAX_DEPTH = 8;

    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public PathsHandler(CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
        this.intel = intel;
        this.facts = facts;
        this.mapper = mapper;
    }

    /**
     * The paths with every entry point that is not a test first, each group shortest first as found. The tool's output
     * budget drops items from the end of the list, so a {@code main} path behind hundreds of tests was dropped before
     * any test (wave UXa review, F22-7).
     */
    static List<EntryPath> entryPointsBeforeTests(List<EntryPath> paths) {
        List<EntryPath> ordered = new ArrayList<>();
        paths.stream().filter(p -> p.entryPoint().kind() != EntryPointKind.TEST).forEach(ordered::add);
        paths.stream().filter(p -> p.entryPoint().kind() == EntryPointKind.TEST).forEach(ordered::add);
        return ordered;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Nav.Parsed<SymbolId> parsed = Nav.symbol(args, "symbol");
        if (parsed.error().isPresent()) {
            return parsed.error().get();
        }
        SymbolId symbol = parsed.value().orElseThrow();
        Nav.Pinned at = Nav.pinned(scope, args);
        Optional<ToolResult> notReady = Nav.notReady(facts, at);
        if (notReady.isPresent()) {
            return notReady.get();
        }
        if (facts.symbol(at.commit(), symbol).isEmpty()) {
            return Nav.unknownSymbol(symbol, at);
        }
        int maxDepth = args.path("maxDepth").asInt(DEFAULT_MAX_DEPTH);
        PathResult found = intel.searchPaths(at.commit(), symbol, maxDepth);

        ObjectNode result = mapper.createObjectNode();
        result.put("symbol", symbol.value());
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        ArrayNode paths = result.putArray("paths");
        for (EntryPath path : entryPointsBeforeTests(found.paths())) {
            EntryPointFact entry = path.entryPoint();
            ObjectNode node = paths.addObject();
            node.put("entryPoint", entry.displayName());
            node.put("entrySymbol", entry.symbol().value());
            node.put("entryKind", Nav.wire(entry.kind()));
            node.put("crossCutting", entry.crossCutting());
            ArrayNode steps = node.putArray("steps");
            for (CallSite site : path.steps()) {
                ObjectNode step = steps.addObject();
                step.put("symbol", site.caller().value());
                step.put("calls", site.callee().value());
                step.put("path", site.path().value());
                step.put("line", Math.max(1, site.line()));
                step.put("kind", Nav.wire(site.kind()));
                step.put("confidence", Nav.wire(site.confidence()));
                site.via().ifPresent(via -> step.put("via", via.value()));
                Nav.confidenceNote(site.confidence(), site.via()).ifPresent(note -> step.put("note", note));
            }
        }
        Nav.truncated(
                result,
                found.truncated(),
                "The search stopped at its limit: more entry points may reach the symbol than are listed.");
        coverage(found).ifPresent(note -> Nav.note(result, note));
        found.crossCutting().ifPresent(marker -> crossCutting(result, marker));
        boolean itself = found.crossCutting()
                .filter(marker -> marker.symbol().equals(symbol))
                .isPresent();
        if (itself) {
            // Counted, not traced: no path is the answer, not a search that found nothing
            Nav.note(result, found.crossCutting().orElseThrow().note());
        } else if (found.paths().isEmpty()) {
            Nav.note(
                    result,
                    "No entry point reaches the symbol within depth " + maxDepth
                            + ". This does not mean the code is unreachable.");
            ArrayNode reasons = result.putArray("emptyReasons");
            Nav.emptyReasons(facts, at).forEach(reasons::add);
        } else {
            Nav.skippedNote(facts, at).ifPresent(note -> Nav.note(result, note));
        }
        return ToolResult.success(result);
    }

    /**
     * The {@code crossCutting} object of the {@code callers} and {@code paths_to_entry_points} outputs: the wrapper,
     * filter or handler, what it is, how many entry points it applies to, their kinds, a sample and the note (GRF-2).
     */
    static void crossCutting(ObjectNode result, CrossCutting marker) {
        ObjectNode node = result.putObject("crossCutting");
        node.put("symbol", marker.symbol().value());
        node.put("kind", Nav.wire(marker.kind()));
        node.put("wraps", marker.wraps());
        ArrayNode kinds = node.putArray("wrappedKinds");
        marker.wrappedKinds().stream().map(Nav::wire).sorted().forEach(kinds::add);
        ArrayNode sample = node.putArray("sample");
        for (EntryPointFact entry : marker.sample()) {
            ObjectNode item = sample.addObject();
            item.put("entryPoint", entry.displayName());
            item.put("entrySymbol", entry.symbol().value());
            item.put("entryKind", Nav.wire(entry.kind()));
        }
        node.put("note", marker.note());
    }

    /**
     * What the entry points searched cover, when the index recorded only {@code main} methods, as until IDX-2 (APP4-2):
     * GraphQL, REST and the other server entry points are missing, and tests may come from annotations.
     */
    static Optional<String> coverage(PathResult found) {
        if (!found.onlyMainRecorded()) {
            return Optional.empty();
        }
        return Optional.of("Entry points: the index at this commit records only main methods"
                + (found.testsFromAnnotations() ? ", and methods annotated @Test count as tests" : "")
                + ". GraphQL resolvers, REST handlers, filters and background jobs are not entry points yet, so no path"
                + " to them is found.");
    }
}
