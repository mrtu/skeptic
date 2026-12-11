package dev.joao.skeptic.analyse.plan;

/**
 * A review unit's risk term by term (DESIGN §6.6):
 *
 * <pre>
 * risk = layer weight + ln(1 + callers) + entry points reached + sum(signal weights)
 *      + (no test reaches it ? w : 0) - (test-only or docs-only ? w : 0)
 * </pre>
 *
 * @param layer the unit's layer weight
 * @param callers {@code ln(1 + n)} for the {@code n} distinct methods outside the unit that call its symbols directly
 * @param entryPoints the distinct entry points the unit's symbols reach, tests left out, plus every entry point a
 *     cross-cutting symbol among or above them applies to
 * @param signals the sum of the unit's signal weights
 * @param noTest {@link RiskWeights#noTest()} when complete searches found no test reaching any of the unit's changed
 *     methods, else 0
 * @param testOrDocsOnly {@link RiskWeights#testOrDocsOnly()} for a unit in a test-only or docs-only layer, else 0,
 *     taken away
 */
public record RiskBreakdown(
        double layer, double callers, double entryPoints, double signals, double noTest, double testOrDocsOnly) {
    /** The unit's risk, rounded to four decimals so sums in another order compare equal. */
    public double total() {
        double sum = layer + callers + entryPoints + signals + noTest - testOrDocsOnly;
        return Math.round(sum * 10_000.0) / 10_000.0;
    }
}
