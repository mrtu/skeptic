package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the facts tool. Returns the facts pack or a filtered subset by kind.
 */
public final class FactsHandler implements ToolHandler {
    private final FactsStore factsStore;
    private final ObjectMapper mapper;

    public FactsHandler(FactsStore factsStore, ObjectMapper mapper) {
        this.factsStore = factsStore;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        FactsPack pack = factsStore
                .at(scope.pr(), scope.head())
                .orElseGet(() -> factsStore.latest(scope.pr()).orElse(null));

        if (pack == null) {
            return ToolResult.error("not_found", "No facts pack found for PR " + scope.pr());
        }

        // Filter by kind if specified
        List<Fact> facts = pack.facts();
        if (args.has("kind")) {
            String kindStr = args.get("kind").stringValue();
            facts = facts.stream()
                    .filter(f -> f.kind().toString().equals(kindStr))
                    .collect(Collectors.toList());
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("pr", pack.pr().value());
        result.put("head", pack.head().hex());
        result.put("mergeBase", pack.mergeBase().hex());
        result.put("generatedAt", pack.generatedAt().toString());

        ArrayNode factsArray = result.putArray("facts");
        for (Fact fact : facts) {
            ObjectNode factNode = factsArray.addObject();
            factNode.put("id", fact.id());
            factNode.put("kind", fact.kind().toString());
            factNode.put("source", fact.source().toString());
            factNode.put("commit", fact.commit().hex());
            factNode.put("title", fact.title());
            if (fact.payloadJson() != null && !fact.payloadJson().isBlank()) {
                try {
                    factNode.set("payload", mapper.readTree(fact.payloadJson()));
                } catch (Exception e) {
                    factNode.put("payload", fact.payloadJson());
                }
            }
        }

        return ToolResult.success(result);
    }
}
