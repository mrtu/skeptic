package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code overrides(symbol, side?)}: {@code overridden} lists the methods the symbol overrides, nearest first and
 * library methods included, {@code overrides} every indexed override of it, transitively.
 */
public final class OverridesHandler implements ToolHandler {
    /** Most methods walked upwards. A real hierarchy is far smaller, so this only bounds a corrupt index. */
    static final int MAX_UP = 500;

    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public OverridesHandler(CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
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

        // Upwards breadth first, so the nearest declarations come first
        Set<SymbolId> up = new LinkedHashSet<>();
        Deque<SymbolId> queue = new ArrayDeque<>();
        queue.add(symbol);
        boolean cut = false;
        while (!queue.isEmpty()) {
            for (SymbolId parent :
                    facts.overrides(at.commit(), queue.poll()).stream().sorted().toList()) {
                if (up.size() >= MAX_UP) {
                    cut = true;
                    break;
                }
                if (!parent.equals(symbol) && up.add(parent)) {
                    queue.add(parent);
                }
            }
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("symbol", symbol.value());
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        ArrayNode overridden = result.putArray("overridden");
        up.forEach(id -> overridden.add(id.value()));
        ArrayNode overrides = result.putArray("overrides");
        OverrideResult down = intel.searchOverrides(at.commit(), symbol);
        for (SymbolFact fact : down.overrides()) {
            if (!up.contains(fact.id()) && !fact.id().equals(symbol)) {
                overrides.add(fact.id().value());
            }
        }
        List<String> why = new ArrayList<>();
        if (cut) {
            why.add("Cut at " + MAX_UP + " methods: the symbol overrides more than are listed.");
        }
        if (down.truncated()) {
            why.add("Cut at the result limit: more overrides exist than are listed.");
        }
        Nav.truncated(result, !why.isEmpty(), String.join(" ", why));
        return ToolResult.success(result);
    }
}
