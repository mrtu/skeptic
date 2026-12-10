package dev.joao.skeptic.analyse.changes;

/**
 * The architectural layer of a path, from the ordered rules in {@code analyse/changes/layers.json}. ANA-2 adds the
 * weight to a review unit's risk (DESIGN §6.6) and applies the test-only or docs-only discount.
 *
 * @param name the layer's name, such as {@code graphql} or {@code tests}
 * @param weight the layer's term in the risk formula, finite and not negative
 * @param testOnly true for a layer that holds only tests
 * @param docsOnly true for a layer that holds only documentation
 */
public record Layer(String name, double weight, boolean testOnly, boolean docsOnly) {
    public Layer {
        if (name.isBlank()) {
            throw new IllegalArgumentException("blank layer name");
        }
        if (!Double.isFinite(weight) || weight < 0) {
            throw new IllegalArgumentException("layer weight must be finite and not negative: " + weight);
        }
        if (testOnly && docsOnly) {
            throw new IllegalArgumentException("a layer is test-only or docs-only, not both: " + name);
        }
    }
}
