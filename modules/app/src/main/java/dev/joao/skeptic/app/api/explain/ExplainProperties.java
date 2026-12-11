package dev.joao.skeptic.app.api.explain;

import dev.joao.skeptic.app.config.SkepticProperties;
import java.math.BigDecimal;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code skeptic.explain.*}: the agent's explanation of a PR's impacted flows, an {@code EXPLAIN} job (AI-9,
 * explain-mode §7.1). Absent values take the user's defaults below, which {@code ExplainWiring} gives the job and
 * {@code /api/meta} serves. Bound on its own, beside {@link SkepticProperties}, and checked against the review's models
 * when the app starts.
 *
 * @param model the explanation's model, one of the review's ({@code skeptic.review.model} and
 *     {@code allowed-models}). Default the review's model
 * @param effort {@code low}, {@code medium}, {@code high}, {@code xhigh} or {@code max}. Default {@code medium}
 * @param budgetUsd the most one explanation may spend, positive. Default 5. It gets the lesser of this and what
 *     remains under the PR head's cap
 * @param maxDuration an explanation's longest run time, positive, the Mac's sleep not counted. Default 15 minutes
 */
@ConfigurationProperties("skeptic.explain")
public record ExplainProperties(
        @Nullable String model,
        @Nullable String effort,
        @Nullable BigDecimal budgetUsd,
        @Nullable Duration maxDuration) {

    /** The user's choice (explain-mode §7.1): medium effort. */
    public static final String DEFAULT_EFFORT = "medium";

    /** The user's choice (explain-mode §7.1): at most 5 USD per explanation. */
    public static final BigDecimal DEFAULT_BUDGET_USD = new BigDecimal("5");

    /** An explanation's longest run. */
    public static final Duration DEFAULT_MAX_DURATION = Duration.ofMinutes(15);

    public ExplainProperties {
        if (model != null && model.isBlank()) {
            throw new IllegalArgumentException("skeptic.explain.model must not be blank when set");
        }
        if (effort != null && !SkepticProperties.Review.EFFORTS.contains(effort)) {
            throw new IllegalArgumentException(
                    "skeptic.explain.effort must be low, medium, high, xhigh or max: " + effort);
        }
        if (budgetUsd != null && budgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("skeptic.explain.budget-usd must be positive: " + budgetUsd);
        }
        if (maxDuration != null && (maxDuration.isNegative() || maxDuration.isZero())) {
            throw new IllegalArgumentException("skeptic.explain.max-duration must be positive: " + maxDuration);
        }
    }

    /** No {@code skeptic.explain} section: the defaults. */
    public static ExplainProperties none() {
        return new ExplainProperties(null, null, null, null);
    }

    /** The explanation's model: {@code skeptic.explain.model}, else the review's. */
    public String model(SkepticProperties.Review review) {
        return model != null ? model : review.modelOrDefault();
    }

    public String effortOrDefault() {
        return effort != null ? effort : DEFAULT_EFFORT;
    }

    public BigDecimal budgetOrDefault() {
        return budgetUsd != null ? budgetUsd : DEFAULT_BUDGET_USD;
    }

    public Duration maxDurationOrDefault() {
        return maxDuration != null ? maxDuration : DEFAULT_MAX_DURATION;
    }
}
