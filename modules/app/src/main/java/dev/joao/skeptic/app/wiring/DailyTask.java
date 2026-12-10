package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.jobs.Downtime;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.SmartLifecycle;

/**
 * Runs a task once a day while the context runs, on a thread of its own. A run that fails is logged and the next one
 * still comes, which a bare {@code scheduleAtFixedRate} would not do. A paused test context stops it, and a restarted
 * one schedules it again.
 *
 * <p>Two schedules:
 *
 * <ul>
 *   <li>{@link #at}: at a wall-clock time. The task ticks every few minutes and compares the {@link Clock} with the next
 *       due time, so a laptop asleep at the due time runs it on the first tick after it wakes, and then at the due
 *       time again. A fixed-rate delay counts monotonic time, which stops in sleep, so the run would drift later every
 *       day (wave M3 review, WF4-5).
 *   <li>The constructor: after an initial delay, then every period of monotonic time, for tasks whose hour does not
 *       matter.
 * </ul>
 *
 * <p>Either way a run waits for the Mac to be available (JOB-2, {@link Downtime#isAvailable()}): awake for a minute
 * with the network not known down. A due time met in a 2 s DarkWake stays due, and a period's run that finds the Mac
 * just woken is deferred to a retry every {@link #RETRY} of monotonic time. Skeptic never keeps the Mac awake.
 */
@Slf4j
final class DailyTask implements SmartLifecycle {
    /** How often a wall-clock task compares the clock with its due time. */
    static final Duration TICK = Duration.ofMinutes(5);

    /** How often a periodic task's deferred run checks whether the Mac is available yet. */
    static final Duration RETRY = Duration.ofMinutes(1);

    private final String name;
    private final Callable<?> task;
    private final Duration initialDelay;
    private final Duration period;
    private final Optional<WallClock> wallClock;
    private final Downtime downtime;
    private @Nullable ScheduledExecutorService executor;
    private @Nullable ScheduledFuture<?> scheduled;
    private @Nullable ZonedDateTime nextDue;
    /** A periodic run that found the Mac unavailable, waiting for a retry. */
    private boolean deferred;

    /** A daily time in the clock's zone, checked every {@code tick}. */
    private record WallClock(LocalTime at, Clock clock, Duration tick) {}

    /**
     * @param name the thread's name and the log's
     * @param initialDelay before the first run, after the context starts
     * @param period between the starts of two runs
     */
    DailyTask(String name, Callable<?> task, Duration initialDelay, Duration period) {
        this(name, task, initialDelay, period, Downtime.none());
    }

    /** {@link #DailyTask(String, Callable, Duration, Duration)} whose runs wait for the Mac to be available. */
    DailyTask(String name, Callable<?> task, Duration initialDelay, Duration period, Downtime downtime) {
        this(name, task, initialDelay, period, Optional.empty(), downtime);
    }

    private DailyTask(
            String name,
            Callable<?> task,
            Duration initialDelay,
            Duration period,
            Optional<WallClock> wallClock,
            Downtime downtime) {
        this.name = name;
        this.task = task;
        this.initialDelay = initialDelay;
        this.period = period;
        this.wallClock = wallClock;
        this.downtime = downtime;
    }

    /** Runs {@code task} every day at {@code at} in the clock's zone, checked every {@link #TICK}. */
    static DailyTask at(String name, Callable<?> task, LocalTime at, Clock clock) {
        return at(name, task, at, clock, TICK);
    }

    /** {@link #at(String, Callable, LocalTime, Clock)}, checked every {@code tick}. */
    static DailyTask at(String name, Callable<?> task, LocalTime at, Clock clock, Duration tick) {
        return at(name, task, at, clock, tick, Downtime.none());
    }

    /** {@link #at(String, Callable, LocalTime, Clock)} that runs only once the Mac is available. */
    static DailyTask at(String name, Callable<?> task, LocalTime at, Clock clock, Downtime downtime) {
        return at(name, task, at, clock, TICK, downtime);
    }

    /** {@link #at(String, Callable, LocalTime, Clock, Duration)} that runs only once the Mac is available. */
    static DailyTask at(String name, Callable<?> task, LocalTime at, Clock clock, Duration tick, Downtime downtime) {
        return new DailyTask(
                name, task, tick, Duration.ofDays(1), Optional.of(new WallClock(at, clock, tick)), downtime);
    }

    /** The first time at or after {@code now} (exclusive) that is {@code at}: today's when it is still to come. */
    static ZonedDateTime nextAt(LocalTime at, ZonedDateTime now) {
        ZonedDateTime next = now.with(at);
        return next.isAfter(now) ? next : next.plusDays(1);
    }

    /** Between the starts of two runs. */
    Duration period() {
        return period;
    }

    /** When a wall-clock task runs next, empty for a periodic one or before it starts. */
    synchronized Optional<ZonedDateTime> nextDue() {
        return Optional.ofNullable(nextDue);
    }

    @Override
    public synchronized void start() {
        if (scheduled != null) {
            return;
        }
        ScheduledExecutorService started = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name(name).daemon().factory());
        executor = started;
        if (wallClock.isPresent()) {
            WallClock wall = wallClock.get();
            nextDue = nextAt(wall.at(), ZonedDateTime.now(wall.clock()));
            scheduled = started.scheduleWithFixedDelay(
                    this::tick, wall.tick().toMillis(), wall.tick().toMillis(), TimeUnit.MILLISECONDS);
        } else {
            scheduled = started.scheduleAtFixedRate(
                    this::fire, initialDelay.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS);
            @SuppressWarnings("unused")
            var retries = started.scheduleWithFixedDelay(
                    this::retryDeferred, RETRY.toMillis(), RETRY.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    /** A periodic task's run: now if the Mac is available, else deferred to the next {@link #retryDeferred()}. */
    void fire() {
        if (downtime.isAvailable()) {
            runOnce();
            return;
        }
        synchronized (this) {
            deferred = true;
        }
        log.info("{} is due but the Mac has just woken or is offline: it runs once the Mac is available", name);
    }

    /** Runs a deferred periodic run once the Mac is available. */
    void retryDeferred() {
        synchronized (this) {
            if (!deferred || !downtime.isAvailable()) {
                return;
            }
            deferred = false;
        }
        runOnce();
    }

    /**
     * One check of a wall-clock task: runs it when its due time has come, then makes the next due time the first
     * after now, so a run missed in sleep happens once, not once per missed day.
     */
    void tick() {
        if (claimDue()) {
            runOnce();
        }
    }

    /** True when the due time has come, which moves it to the next one. The run itself happens outside the lock. */
    private synchronized boolean claimDue() {
        ZonedDateTime due = nextDue;
        if (wallClock.isEmpty() || due == null) {
            return false;
        }
        WallClock wall = wallClock.get();
        ZonedDateTime now = ZonedDateTime.now(wall.clock());
        if (now.isBefore(due)) {
            return false;
        }
        if (!downtime.isAvailable()) {
            // A DarkWake, a wake seconds ago or no network: it stays due for the next tick (JOB-2)
            log.info("{} is due but the Mac has just woken or is offline: it runs once the Mac is available", name);
            return false;
        }
        nextDue = nextAt(wall.at(), now);
        return true;
    }

    private void runOnce() {
        try {
            Object result = task.call();
            log.info("{} ran: {}", name, result);
        } catch (Exception e) {
            log.warn("{} failed, it runs again in {}", name, period, e);
        }
    }

    @Override
    public synchronized void stop() {
        ScheduledExecutorService running = executor;
        if (running != null) {
            running.shutdownNow();
        }
        executor = null;
        scheduled = null;
        nextDue = null;
    }

    @Override
    public synchronized boolean isRunning() {
        return scheduled != null;
    }
}
