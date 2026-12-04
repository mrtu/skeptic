package dev.joao.skeptic.core.model;

/** A GitHub pull request number in the netspring repository. */
public record PrNumber(int value) {
    public PrNumber {
        Checks.require(value > 0, "PR number must be positive: " + value);
    }

    public static PrNumber of(int value) {
        return new PrNumber(value);
    }

    @Override
    public String toString() {
        return Integer.toString(value);
    }
}
