package dev.joao.skeptic.ai.runner;

import java.time.Duration;

/**
 * Timing of the runner.
 *
 * @param terminateGrace SIGTERM to SIGKILL, for cancel and abort (DESIGN §5.5: 10 seconds)
 * @param expansionTimeout how long to wait for the skill expansion in the session transcript
 * @param canarySettle how long a canary connection that arrives before any Bash call waits for the stream
 *     to catch up before it is classified, in case the reader is behind
 * @param maxDuration the run is terminated after this long
 * @param prices for the streamed cost estimate
 */
public record RunnerOptions(
        Duration terminateGrace,
        Duration expansionTimeout,
        Duration canarySettle,
        Duration maxDuration,
        PriceTable prices) {

    public static RunnerOptions defaults() {
        return new RunnerOptions(
                Duration.ofSeconds(10),
                Duration.ofSeconds(60),
                Duration.ofMillis(250),
                Duration.ofHours(3),
                PriceTable.defaults());
    }
}
