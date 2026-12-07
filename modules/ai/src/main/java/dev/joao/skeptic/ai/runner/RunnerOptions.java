package dev.joao.skeptic.ai.runner;

import java.time.Duration;

/**
 * Timing of the runner. The expansion timeout and the maximum duration are measured on the runner's
 * {@link java.time.Clock}, so a test can drive them.
 *
 * @param terminateGrace SIGTERM to SIGKILL, for cancel and abort (DESIGN §5.5: 10 seconds)
 * @param expansionTimeout how long to wait for the skill expansion in the session transcript while
 *     {@code claude} runs. Once it has exited, one last read decides
 * @param maxDuration the run is terminated after this long
 * @param prices for the streamed cost estimate
 */
public record RunnerOptions(
        Duration terminateGrace, Duration expansionTimeout, Duration maxDuration, PriceTable prices) {

    /**
     * The earlier form with a canary settle time, which was never read: every canary connection is fatal at once
     * (DESIGN §7.4). The value is ignored. Kept only until {@code app} and {@code workflows} use the four-argument
     * form (FIX-4 request), then removed.
     */
    public RunnerOptions(
            Duration terminateGrace,
            Duration expansionTimeout,
            Duration ignoredCanarySettle,
            Duration maxDuration,
            PriceTable prices) {
        this(terminateGrace, expansionTimeout, maxDuration, prices);
    }

    /** Always zero: see the five-argument constructor. Removed with it. */
    public Duration canarySettle() {
        return Duration.ZERO;
    }

    public static RunnerOptions defaults() {
        return new RunnerOptions(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofHours(3), PriceTable.defaults());
    }
}
