package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** {@code callees(symbol, side?)}: the symbol's direct calls and method references in source order. */
public final class CalleesHandler implements ToolHandler {
    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public CalleesHandler(CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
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
        CalleeResult found = intel.searchCallees(at.commit(), symbol);

        ObjectNode result = mapper.createObjectNode();
        result.put("symbol", symbol.value());
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        ArrayNode sites = result.putArray("sites");
        for (CallSite site : found.sites()) {
            Nav.site(sites.addObject(), site);
        }
        Nav.truncated(
                result, found.truncated(), "Cut at the result limit: the symbol makes more calls than are listed.");
        if (found.sites().isEmpty()) {
            Nav.note(result, "The symbol makes no calls and passes no method references the index recorded.");
        }
        return ToolResult.success(result);
    }
}
