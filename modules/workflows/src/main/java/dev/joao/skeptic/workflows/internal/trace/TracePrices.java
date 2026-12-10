package dev.joao.skeptic.workflows.internal.trace;

import dev.joao.skeptic.ai.runner.PriceTable;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The price table of the live cost estimate, {@code workflows/trace/prices.json}: USD per million tokens per model,
 * for input, output, cache writes and cache reads. A model is matched exactly, else by the longest known id it
 * starts with followed by {@code @}, {@code [} or {@code -}, so a dated or tagged id finds its family. An unknown
 * model has no price: the trace then shows tokens and no estimate.
 */
public final class TracePrices {

    static final String RESOURCE = "/workflows/trace/prices.json";

    private final Map<String, PriceTable.Price> models;

    public TracePrices(Map<String, PriceTable.Price> models) {
        this.models = Map.copyOf(models);
    }

    /** The table in this module's resources. */
    public static TracePrices bundled() {
        return Holder.BUNDLED;
    }

    /** The price of {@code model}, if the table knows it or its family. */
    public Optional<PriceTable.Price> of(String model) {
        PriceTable.Price exact = models.get(model);
        if (exact != null) {
            return Optional.of(exact);
        }
        return models.keySet().stream()
                .filter(id -> model.length() > id.length()
                        && model.startsWith(id)
                        && "@[-".indexOf(model.charAt(id.length())) >= 0)
                .max(Comparator.comparingInt(String::length))
                .map(models::get);
    }

    /** The cost in USD of one message's usage at {@code price}. */
    public static double cost(PriceTable.Price price, long input, long output, long cacheWrite, long cacheRead) {
        return (input * price.input()
                        + output * price.output()
                        + cacheWrite * price.cacheWrite()
                        + cacheRead * price.cacheRead())
                / 1_000_000.0;
    }

    static TracePrices read(InputStream json) throws IOException {
        JsonNode models = JsonMapper.builder().build().readTree(json).path("models");
        if (!models.isObject() || models.isEmpty()) {
            throw new IOException("prices.json has no models");
        }
        Map<String, PriceTable.Price> prices = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : models.properties()) {
            JsonNode p = entry.getValue();
            prices.put(
                    entry.getKey(),
                    new PriceTable.Price(
                            rate(p, "input", entry.getKey()),
                            rate(p, "output", entry.getKey()),
                            rate(p, "cacheWrite", entry.getKey()),
                            rate(p, "cacheRead", entry.getKey())));
        }
        return new TracePrices(prices);
    }

    private static double rate(JsonNode price, String field, String model) throws IOException {
        JsonNode value = price.path(field);
        if (!value.isNumber() || value.doubleValue() < 0 || !Double.isFinite(value.doubleValue())) {
            throw new IOException("prices.json: " + model + " has no valid " + field);
        }
        return value.doubleValue();
    }

    private static final class Holder {
        static final TracePrices BUNDLED = load();

        private static TracePrices load() {
            try (InputStream in = TracePrices.class.getResourceAsStream(RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException(RESOURCE + " is missing");
                }
                return read(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
