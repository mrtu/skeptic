package dev.joao.skeptic.app.poller;

import dev.joao.skeptic.jobs.Downtime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;

/**
 * Runs the {@link PrPoller} every {@code interval} by the {@link Clock}, on a thread of its own while the context
 * runs. A tick every {@link #TICK} compares the clock with the next due time, so a poll that fell due while the Mac
 * slept runs on the first tick once it is available again (JOB-2), never in a DarkWake, and once, not once per missed
 * interval. The first poll is due when the schedule starts. A clock set back restarts the interval from then.
 *
 * <p>A poll that fails is logged and the next one still comes: nothing a poll does is fatal.
 */
@Slf4j
public final class PollerSchedule implements SmartLifecycle {

    /** How often the clock is compared with the due time. */
    public static final Duration TICK = Duration.ofMinutes(1);

    private final PrPoller poller;
    private final Clock clock;
    private final Duration interval;
    private final Downtime downtime;
    private @Nullable ScheduledExecutorService executor;
    private @Nullable Instant due;
    private @Nullable Instant last;

    public PollerSchedule(PrPoller poller, Clock clock, Duration interval, Downtime downtime) {
        if (interval.isNegative() || interval.isZero()) {
            throw new IllegalArgumentException("the poll interval must be positive: " + interval);
        }
        this.poller = poller;
        this.clock = clock;
        this.interval = interval;
        this.downtime = downtime;
    }

    /** Between two polls. */
    public Duration interval() {
        return interval;
    }

    /** When the next poll is due, empty before the schedule starts. */
    public synchronized Optional<Instant> due() {
        return Optional.ofNullable(due);
    }

    @Override
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        arm();
        ScheduledExecutorService started = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("pr-poller").daemon().factory());
        executor = started;
        @SuppressWarnings("unused")
        var ticks = started.scheduleWithFixedDelay(this::tick, 0, TICK.toMillis(), TimeUnit.MILLISECONDS);
        log.info("PR poller on, every {}", interval);
    }

    /** Makes the first poll due now, without the thread that ticks: {@link #start()} and tests that tick by hand. */
    synchronized void arm() {
        due = clock.instant();
        last = null;
    }

    /**
     * One comparison of the clock with the due time: polls when it has come and the Mac is available. Returns the poll
     * when one ran.
     */
    public Optional<PrPoller.Poll> tick() {
        if (!claimDue()) {
            return Optional.empty();
        }
        try {
            PrPoller.Poll poll = poller.poll();
            log.info(
                    "PR poller: {} PRs awaiting review, sync enqueued for {}, {} failed",
                    poll.found(),
                    poll.enqueued(),
                    poll.failures().size());
            return Optional.of(poll);
        } catch (RuntimeException e) {
            log.warn("PR poller failed, it polls again in {}", interval, e);
            return Optional.empty();
        }
    }

    private synchronized boolean claimDue() {
        Instant next = due;
        if (next == null) {
            return false;
        }
        Instant now = clock.instant();
        Instant previous = last;
        if (previous != null && now.isBefore(previous)) {
            // The clock went back: the interval starts again from now
            due = now.plus(interval);
            last = now;
            return false;
        }
        last = now;
        if (now.isBefore(next)) {
            return false;
        }
        if (!downtime.isAvailable()) {
            log.info("PR poll is due but the Mac has just woken or is offline: it polls once the Mac is available");
            return false;
        }
        due = now.plus(interval);
        return true;
    }

    @Override
    public synchronized void stop() {
        ScheduledExecutorService running = executor;
        if (running != null) {
            running.shutdownNow();
        }
        executor = null;
        due = null;
        last = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }
}
