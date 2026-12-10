package dev.joao.skeptic.ai.runner;

import java.time.Duration;

/**
 * Timing of the runner. The expansion timeout, the maximum duration and the stall timeout are measured on the
 * runner's monotonic source, which stops while the Mac sleeps, so they count run time only and a test can drive them.
 *
 * @param terminateGrace SIGTERM to SIGKILL, for cancel and abort (DESIGN §5.5: 10 seconds)
 * @param expansionTimeout how long to wait for the skill expansion in the session transcript while
 *     {@code claude} runs. Once it has exited, one last read decides
 * @param maxDuration the run is terminated after this long
 * @param prices for the streamed cost estimate
 * @param stallTimeout a run that writes nothing for this long is stopped as stalled (JOB-2): its connection is
 *     presumed lost, after a sleep or a network drop, and it ends {@link RunStatus#INTERRUPTED}
 * @param sleepThreshold a wall-clock delta more than this beyond the monotonic delta is a sleep of the Mac
 */
public record RunnerOptions(
        Duration terminateGrace,
        Duration expansionTimeout,
        Duration maxDuration,
        PriceTable prices,
        Duration stallTimeout,
        Duration sleepThreshold) {

    /** Thirty minutes: longer than any one turn's silence, and than the API client's own ten-minute timeout. */
    public static final Duration DEFAULT_STALL_TIMEOUT = Duration.ofMinutes(30);

    /** As {@code Downtime.SLEEP_THRESHOLD} in {@code jobs}. */
    public static final Duration DEFAULT_SLEEP_THRESHOLD = Duration.ofSeconds(30);

    /** Options with the default stall timeout and sleep threshold. */
    public RunnerOptions(Duration terminateGrace, Duration expansionTimeout, Duration maxDuration, PriceTable prices) {
        this(terminateGrace, expansionTimeout, maxDuration, prices, DEFAULT_STALL_TIMEOUT, DEFAULT_SLEEP_THRESHOLD);
    }

    public static RunnerOptions defaults() {
        return new RunnerOptions(
                Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofHours(3), PriceTable.defaults());
    }
}
