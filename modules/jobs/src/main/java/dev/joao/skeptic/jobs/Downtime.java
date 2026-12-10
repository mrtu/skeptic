package dev.joao.skeptic.jobs;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The Mac's down times (JOB-2): sleep, wake and network loss. Skeptic never keeps the Mac awake (no power assertion,
 * no {@code caffeinate}): it runs when the machine is available and accounts for the rest.
 *
 * <p><b>Sleep</b> is told from load by comparing a monotonic source ({@code System.nanoTime()} in the app, which stops
 * while macOS sleeps) with the wall {@link java.time.Clock} at each {@link #check()}: under load both advance alike,
 * while a wall-clock jump more than {@link #SLEEP_THRESHOLD} beyond the monotonic delta is a sleep of that difference,
 * ending at the check. A wall clock set back is not a sleep: the check starts afresh. Each sleep is recorded as a
 * system event ({@code SLEEP}) and heard by {@link #onSleep} listeners. A wake is dated by the check that sees it, so
 * the app checks on a short tick, and every question ({@link #awakeFor()}, {@link #isAvailable()}...) checks first.
 *
 * <p><b>Network loss</b> is learnt from the failures themselves (a connection refused or reset, a DNS failure), never by
 * polling outside services: whoever meets one calls {@link #networkLost}. The network counts as down until
 * {@link #NETWORK_RETRY} of run time passed or the machine woke again.
 *
 * <p><b>Available</b> means awake for at least {@link #MIN_AWAKE} with the network not known down: never a 2 s DarkWake.
 * Scheduled work and the index child wait for it.
 */
public interface Downtime {
    /** A wall-clock jump at most this far beyond the monotonic delta is drift, a step of the clock or noise. */
    Duration SLEEP_THRESHOLD = Duration.ofSeconds(30);

    /** How long the machine must have been awake before scheduled or background work starts. */
    Duration MIN_AWAKE = Duration.ofMinutes(1);

    /** How long, in run time, a reported network loss keeps the network counted as down. */
    Duration NETWORK_RETRY = Duration.ofMinutes(5);

    /** The {@code SLEEP} system event's kind. */
    String SLEEP = "SLEEP";

    /** The {@code NETWORK_LOST} system event's kind. */
    String NETWORK_LOST = "NETWORK_LOST";

    /** A sleep found by a check: the wall-clock time between {@code from} and {@code to} passed with the Mac asleep. */
    record Sleep(Instant from, Instant to) {
        public Duration length() {
            return Duration.between(from, to);
        }
    }

    /**
     * A recorded down time.
     *
     * @param kind {@link #SLEEP} or {@link #NETWORK_LOST}
     * @param to when it ended, empty for a network loss (its end is not observed)
     * @param detail what reported a network loss and what it met, empty for a sleep
     */
    record SystemEvent(String kind, Instant from, Optional<Instant> to, String detail) {}

    /** Compares the two clocks with the previous check: the sleep between them, if there was one. */
    Optional<Sleep> check();

    /**
     * Run time since the last wake, after a check. Before the first sleep it finds, the machine counts as awake for
     * {@link #MIN_AWAKE} already at start: Skeptic starts in the user's session.
     */
    Duration awakeFor();

    /** Every sleep found so far, added up, after a check. */
    Duration sleptSoFar();

    /** The monotonic source, in nanoseconds. Only differences between its values mean anything. */
    long nanos();

    /** Records that {@code where} met a network failure, {@code detail} saying which. */
    void networkLost(String where, String detail);

    /** Whether a network loss was reported less than {@link #NETWORK_RETRY} ago, and not before the last wake. */
    boolean networkDown();

    /** Awake for at least {@link #MIN_AWAKE}, with the network not known down. */
    default boolean isAvailable() {
        return awakeFor().compareTo(MIN_AWAKE) >= 0 && !networkDown();
    }

    /** Called with each sleep a check finds, on the checking thread. Exceptions are logged and ignored. */
    void onSleep(Consumer<Sleep> listener);

    /** The newest {@code limit} system events, newest first. Empty when nothing is stored. */
    List<SystemEvent> recent(int limit);

    /** A machine that never sleeps and never loses the network: for callers with no down times to account for. */
    static Downtime none() {
        return NoDowntime.INSTANCE;
    }
}
