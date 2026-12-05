package dev.joao.skeptic.ai.runner;

import java.util.Map;

/**
 * USD per million tokens, for the runner's own streamed cost estimate. The estimate is a guard on top of
 * {@code --max-budget-usd}, not an invoice (DESIGN §5.6).
 *
 * @param models prices by model id
 * @param fallback prices for a model not in the table. The default is the most expensive known model, so an
 *     unknown model stops early rather than late
 */
public record PriceTable(Map<String, Price> models, Price fallback) {
    public PriceTable {
        models = Map.copyOf(models);
    }

    /** Prices per million tokens. Cache writes are the 5-minute rate. */
    public record Price(double input, double output, double cacheWrite, double cacheRead) {}

    public Price priceOf(String model) {
        return models.getOrDefault(model, fallback);
    }

    /**
     * First-party list prices (claude-api skill, cached 2026-11-03). Vertex prices are partner prices and may
     * differ. The Haiku 5.5 rates reproduce the cost {@code claude} reported in the AI-4 probe exactly.
     */
    public static PriceTable defaults() {
        Price opus = new Price(4.00, 20.00, 5.00, 0.20);
        return new PriceTable(
                Map.of(
                        "claude-opus-5-5", opus,
                        "claude-sonnet-5-5", new Price(2.00, 10.00, 2.50, 0.10),
                        "claude-haiku-5-5", new Price(0.10, 0.50, 0.125, 0.01)),
                opus);
    }
}
