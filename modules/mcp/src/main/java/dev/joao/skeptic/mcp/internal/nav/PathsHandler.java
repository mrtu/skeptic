package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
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
        for (EntryPath path : found.paths()) {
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
        if (found.paths().isEmpty()) {
            Nav.note(
                    result,
                    "No entry point reaches the symbol within depth " + maxDepth
                            + ". This does not mean the code is unreachable.");
            ArrayNode reasons = result.putArray("emptyReasons");
            Nav.emptyReasons(facts, at).forEach(reasons::add);
        }
        return ToolResult.success(result);
    }
}
