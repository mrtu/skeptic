package dev.joao.skeptic.analyse.plan;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The weights of the risk formula's two switched terms (DESIGN §6.6), from the resource {@code
 * analyse/plan/risk.json}. The layer weights are the layer rules' ({@code analyse/changes/layers.json}) and the signal
 * weights {@link dev.joao.skeptic.analyse.signals.SignalWeights}'.
 *
 * @param noTest added when no test reaches a unit's changed methods
 * @param testOrDocsOnly taken away for a unit in a test-only or docs-only layer
 */
public record RiskWeights(double noTest, double testOrDocsOnly) {
    private static final String RESOURCE = "/analyse/plan/risk.json";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    public RiskWeights {
        check("noTest", noTest);
        check("testOrDocsOnly", testOrDocsOnly);
    }

    /** The weights in {@code analyse/plan/risk.json}. */
    public static RiskWeights defaults() {
        try (InputStream in = RiskWeights.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Weights from JSON in the shape of {@code risk.json}.
     *
     * @throws IllegalArgumentException when the JSON is malformed, or a weight is missing, not a number, negative or not
     *     finite
     */
    public static RiskWeights parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("risk weights are not JSON: " + e.getOriginalMessage(), e);
        }
        return new RiskWeights(number(root, "noTest"), number(root, "testOrDocsOnly"));
    }

    private static double number(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isNumber()) {
            throw new IllegalArgumentException("risk weight " + field + " is missing or not a number");
        }
        return node.asDouble();
    }

    private static void check(String name, double weight) {
        if (!Double.isFinite(weight) || weight < 0) {
            throw new IllegalArgumentException("risk weight " + name + " must be finite and not negative: " + weight);
        }
    }
}
