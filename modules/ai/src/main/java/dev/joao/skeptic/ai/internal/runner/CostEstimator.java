package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.ai.runner.PriceTable;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Estimates the cost of a run from the {@code usage} of each streamed assistant message. Real traces repeat
 * a message's usage on every event of that message (one per content block), so the latest usage per message
 * id counts once.
 */
public final class CostEstimator {
    private final PriceTable prices;
    private final Map<String, Double> byMessage = new LinkedHashMap<>();
    private int anonymous;

    public CostEstimator(PriceTable prices) {
        this.prices = prices;
    }

    /** Adds one {@code assistant} event and returns the new total. */
    public double add(JsonNode assistantEvent) {
        JsonNode message = assistantEvent.path("message");
        JsonNode usage = message.path("usage");
        if (!usage.isObject()) {
            return total();
        }
        PriceTable.Price price = prices.priceOf(message.path("model").asString(""));
        double cost = (usage.path("input_tokens").asLong(0) * price.input()
                        + usage.path("output_tokens").asLong(0) * price.output()
                        + usage.path("cache_creation_input_tokens").asLong(0) * price.cacheWrite()
                        + usage.path("cache_read_input_tokens").asLong(0) * price.cacheRead())
                / 1_000_000.0;
        String id = message.path("id").asString("");
        byMessage.put(id.isEmpty() ? "anonymous-" + anonymous++ : id, cost);
        return total();
    }

    public double total() {
        return byMessage.values().stream().mapToDouble(Double::doubleValue).sum();
    }
}
