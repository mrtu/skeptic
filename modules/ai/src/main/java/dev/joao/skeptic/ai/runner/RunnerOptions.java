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

    public static RunnerOptions defaults() {
        return new RunnerOptions(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofHours(3), PriceTable.defaults());
    }
}
