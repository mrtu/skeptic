package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the facts tool. Returns the facts pack at the review's pinned head, or a subset by kind. Kinds use
 * the contract's spelling ({@code file-class}), and every payload is a JSON object, as the output schema says.
 */
public final class FactsHandler implements ToolHandler {
    private final FactsStore factsStore;
    private final ObjectMapper mapper;

    public FactsHandler(FactsStore factsStore, ObjectMapper mapper) {
        this.factsStore = factsStore;
        this.mapper = mapper;
    }

    /** The contract's name for a kind: {@code FILE_CLASS} is {@code file-class}. */
    public static String wireName(FactKind kind) {
        return kind.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<FactsPack> found = factsStore.at(scope.pr(), scope.head());
        if (found.isEmpty()) {
            return ToolResult.error(
                    "not_found",
                    "No facts pack for PR " + scope.pr() + " at this review's head "
                            + scope.head().hex() + ". The facts are not available for this review");
        }
        FactsPack pack = found.get();

        List<Fact> facts = pack.facts();
        if (args.path("kind").isString()) {
            String kind = args.get("kind").stringValue();
            facts = facts.stream().filter(f -> wireName(f.kind()).equals(kind)).toList();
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
            factNode.put("kind", wireName(fact.kind()));
            factNode.put("source", fact.source().name());
            factNode.put("commit", fact.commit().hex());
            factNode.put("title", fact.title());
            payload(fact).ifPresent(p -> factNode.set("payload", p));
        }

        return ToolResult.success(result);
    }

    /**
     * The payload as an object: a JSON object as stored, other JSON wrapped as {@code {"value": ...}} and text that
     * is not JSON as {@code {"raw": "..."}}. Empty when there is no payload.
     */
    private Optional<JsonNode> payload(Fact fact) {
        String text = fact.payloadJson();
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode parsed = mapper.readTree(text);
            if (parsed.isObject()) {
                return Optional.of(parsed);
            }
            return Optional.of(mapper.createObjectNode().set("value", parsed));
        } catch (JacksonException e) {
            return Optional.of(mapper.createObjectNode().put("raw", text));
        }
    }
}
