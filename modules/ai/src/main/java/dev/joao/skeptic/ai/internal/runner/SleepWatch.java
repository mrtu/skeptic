package dev.joao.skeptic.ai.internal.runner;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.LongSupplier;

/**
 * Sees the Mac's sleeps during one run (JOB-2): the monotonic source stops while macOS sleeps and the wall clock does
 * not, so a wall-clock delta more than {@code threshold} beyond the monotonic delta since the previous observation is
 * a sleep. Load moves both alike. Thread-safe.
 */
final class SleepWatch {
    private final Clock clock;
    private final LongSupplier nanos;
    private final Duration threshold;
    private Instant lastWall;
    private long lastNanos;
    private Duration slept = Duration.ZERO;

    SleepWatch(Clock clock, LongSupplier nanos, Duration threshold) {
        this.clock = clock;
        this.nanos = nanos;
        this.threshold = threshold;
        this.lastWall = clock.instant();
        this.lastNanos = nanos.getAsLong();
    }

    /** True when the Mac slept since the previous observation. */
    synchronized boolean observe() {
        Instant wall = clock.instant();
        long now = nanos.getAsLong();
        Duration gap = Duration.between(lastWall, wall).minusNanos(now - lastNanos);
        lastWall = wall;
        lastNanos = now;
        if (gap.compareTo(threshold) <= 0) {
            return false;
        }
        slept = slept.plus(gap);
        return true;
    }

    /** Every sleep seen so far, added up. */
    synchronized Duration slept() {
        return slept;
    }
}
