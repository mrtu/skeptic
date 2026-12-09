package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** {@code symbol(query, side?, limit?)}: symbols whose name or id contains the query, at BASE or HEAD. */
public final class SymbolHandler implements ToolHandler {
    static final int DEFAULT_LIMIT = 20;

    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public SymbolHandler(CodeFacts facts, ObjectMapper mapper) {
        this.facts = facts;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Nav.Pinned at = Nav.pinned(scope, args);
        Optional<ToolResult> notReady = Nav.notReady(facts, at);
        if (notReady.isPresent()) {
            return notReady.get();
        }
        String query = args.path("query").asString("");
        int limit = args.path("limit").asInt(DEFAULT_LIMIT);
        // One more than asked, to know whether the list was cut
        List<SymbolFact> found = facts.search(at.commit(), query, limit + 1);

        ObjectNode result = mapper.createObjectNode();
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        ArrayNode symbols = result.putArray("symbols");
        for (SymbolFact fact : found.subList(0, Math.min(limit, found.size()))) {
            ObjectNode node = symbols.addObject();
            node.put("id", fact.id().value());
            node.put("kind", Nav.wire(fact.kind()));
            node.put("signature", fact.signature());
            fact.javadoc().ifPresent(doc -> node.put("javadoc", doc));
            node.put("path", fact.location().path().value());
            node.put("line", Math.max(1, fact.namePosition().line()));
        }
        Nav.truncated(
                result,
                found.size() > limit,
                "Cut at the limit: more symbols match than are listed. Narrow the query or raise limit.");
        if (found.isEmpty()) {
            Nav.note(
                    result,
                    "No Java symbol at the " + at.label() + " has a name or id containing " + Nav.quote(query)
                            + ". The index covers .java files only: use grep for other files.");
        }
        return ToolResult.success(result);
    }
}
