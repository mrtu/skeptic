package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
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

/**
 * {@code callers(symbol, depth?, side?)}: callers breadth first, with confidence and "via" marks on every site. An
 * empty list comes with the reasons it may be wrong, and a cut list says so.
 */
public final class CallersHandler implements ToolHandler {
    static final int DEFAULT_DEPTH = 3;

    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public CallersHandler(CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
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
        int depth = args.path("depth").asInt(DEFAULT_DEPTH);
        CallerResult found = intel.searchCallers(at.commit(), symbol, depth);
        boolean declared = facts.symbol(at.commit(), symbol).isPresent();
        if (!declared && found.sites().isEmpty()) {
            return Nav.unknownSymbol(symbol, at);
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("symbol", symbol.value());
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        ArrayNode sites = result.putArray("sites");
        for (CallSite site : found.sites()) {
            Nav.site(sites.addObject(), site);
        }
        Nav.truncated(result, found.truncated(), "Cut at the search limit: more callers exist than are listed.");
        found.crossCutting().ifPresent(marker -> PathsHandler.crossCutting(result, marker));
        if (found.sites().isEmpty()) {
            Nav.note(result, "No callers found within depth " + depth + ". This does not mean the code is unused.");
            ArrayNode reasons = result.putArray("emptyReasons");
            Nav.emptyReasons(facts, at).forEach(reasons::add);
        } else {
            if (!declared) {
                Nav.note(
                        result,
                        "The symbol is not declared in the indexed source (JDK, a library or unresolved): these are"
                                + " the calls to it the index recorded.");
            }
            Nav.skippedNote(facts, at).ifPresent(note -> Nav.note(result, note));
        }
        return ToolResult.success(result);
    }
}
