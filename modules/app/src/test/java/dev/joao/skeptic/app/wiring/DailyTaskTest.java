package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobsModule;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The schedule FIX-9's run-directory cleanup runs on: a failed run doesn't end it, and stopping does. */
class DailyTaskTest {

    @Test
    void aFailedRunIsFollowedByTheNextOne() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch third = new CountDownLatch(3);
        DailyTask task = new DailyTask(
                "test-task",
                () -> {
                    runs.incrementAndGet();
                    third.countDown();
                    if (runs.get() == 1) {
                        throw new java.io.IOException("the first sweep fails");
                    }
                    return "swept";
                },
                Duration.ZERO,
                Duration.ofMillis(5));

        task.start();
        try {
            assertThat(third.await(10, TimeUnit.SECONDS))
                    .as("runs after a failure")
                    .isTrue();
            assertThat(task.isRunning()).isTrue();
        } finally {
            task.stop();
        }
        assertThat(task.isRunning()).isFalse();
    }

    /**
     * The nightly runs at its wall-clock time however long the laptop slept, once per due time (WF4-5). Started at
     * 09:00 and asleep from 22:00 to 08:00, a fixed-rate delay of a day would run it at about 13:00 the next day,
     * since monotonic time stops in sleep.
     */
    @Test
    void aWallClockTaskRunsAtItsTimeAndOnceOnWakingAfterASleptDueTime() {
        AtomicInteger runs = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-08T09:00:00Z"));
        DailyTask task = DailyTask.at("nightly", runs::incrementAndGet, LocalTime.of(3, 0), clock, Duration.ofDays(9));
        task.start();
        try {
            assertThat(task.nextDue()).contains(ZonedDateTime.parse("2026-12-09T03:00:00Z"));
            task.tick();
            assertThat(runs).as("not due at 09:00").hasValue(0);

            clock.set(Instant.parse("2026-12-09T02:59:00Z"));
            task.tick();
            assertThat(runs).hasValue(0);

            clock.set(Instant.parse("2026-12-09T03:04:00Z"));
            task.tick();
            assertThat(runs).as("due at 03:00").hasValue(1);
            task.tick();
            assertThat(runs).as("once per due time").hasValue(1);
            assertThat(task.nextDue()).contains(ZonedDateTime.parse("2026-12-10T03:00:00Z"));

            // Asleep from 22:00 through two due times, awake at 08:00
            clock.set(Instant.parse("2026-12-11T08:00:00Z"));
            task.tick();
            task.tick();
            assertThat(runs).as("once on waking, not once per missed day").hasValue(2);
            assertThat(task.nextDue()).contains(ZonedDateTime.parse("2026-12-12T03:00:00Z"));
        } finally {
            task.stop();
        }
    }

    @Test
    void aWallClockTaskThatFailsRunsAgainTheNextDay() {
        AtomicInteger runs = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-08T03:30:00Z"));
        DailyTask task = DailyTask.at(
                "nightly",
                () -> {
                    runs.incrementAndGet();
                    throw new java.io.IOException("the prune failed");
                },
                LocalTime.of(3, 0),
                clock,
                Duration.ofDays(9));
        task.start();
        try {
            assertThat(task.nextDue()).as("today's has passed").contains(ZonedDateTime.parse("2026-12-09T03:00:00Z"));
            clock.set(Instant.parse("2026-12-09T03:00:00Z"));
            task.tick();
            clock.set(Instant.parse("2026-12-10T03:00:00Z"));
            task.tick();
            assertThat(runs).hasValue(2);
            assertThat(task.period()).isEqualTo(Duration.ofDays(1));
        } finally {
            task.stop();
        }
        assertThat(task.nextDue()).isEmpty();
    }

    @Test
    void aWallClockTaskTicksOnItsOwnThread() throws InterruptedException {
        CountDownLatch ran = new CountDownLatch(1);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-08T09:00:00Z"));
        DailyTask task = DailyTask.at(
                "nightly",
                () -> {
                    ran.countDown();
                    return null;
                },
                LocalTime.of(3, 0),
                clock,
                Duration.ofMillis(5));
        task.start();
        try {
            clock.set(Instant.parse("2026-12-09T03:00:00Z"));
            assertThat(ran.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            task.stop();
        }
    }

    @Test
    void nothingRunsBeforeTheInitialDelayOrAfterAStop() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        DailyTask task = new DailyTask("test-task", runs::incrementAndGet, Duration.ofHours(1), Duration.ofDays(1));

        task.start();
        task.start();
        task.stop();

        assertThat(runs).hasValue(0);
        assertThat(task.isRunning()).isFalse();
        // A paused test context restarts it
        CountDownLatch ran = new CountDownLatch(1);
        DailyTask again = new DailyTask(
                "test-task",
                () -> {
                    ran.countDown();
                    return null;
                },
                Duration.ZERO,
                Duration.ofDays(1));
        again.start();
        again.stop();
        again.start();
        try {
            assertThat(ran.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            again.stop();
        }
    }

    /**
     * JOB-2: a due time that passed while the Mac slept runs once after a real wake, never in a 2 s DarkWake. The
     * nightly of 2026-12-10 ran its index jobs in DarkWakes every 16 minutes.
     */
    @Test
    void aWallClockTaskDueInSleepWaitsForTheMacToBeAwakeForAMinute() {
        AtomicInteger runs = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T22:00:00Z"));
        AtomicLong nanos = new AtomicLong(1_000_000_000L);
        Downtime downtime = JobsModule.downtime(clock, nanos::get);
        DailyTask task =
                DailyTask.at("nightly", runs::incrementAndGet, LocalTime.of(3, 0), clock, Duration.ofDays(9), downtime);
        task.start();
        try {
            downtime.check();
            // Asleep past 03:00, then a DarkWake of 2 s: the tick sees the due time, and does not run it
            clock.set(Instant.parse("2026-12-10T03:25:00Z"));
            downtime.check();
            clock.advance(Duration.ofSeconds(2));
            nanos.addAndGet(Duration.ofSeconds(2).toNanos());
            task.tick();
            assertThat(runs).as("not in a DarkWake").hasValue(0);
            assertThat(task.nextDue()).as("still due").contains(ZonedDateTime.parse("2026-12-10T03:00:00Z"));

            // Back to sleep, then the user opens the lid at 08:52 and the Mac stays awake
            clock.set(Instant.parse("2026-12-10T08:52:00Z"));
            downtime.check();
            clock.advance(Duration.ofSeconds(59));
            nanos.addAndGet(Duration.ofSeconds(59).toNanos());
            task.tick();
            assertThat(runs).as("awake for 59 s only").hasValue(0);

            clock.advance(Duration.ofSeconds(1));
            nanos.addAndGet(Duration.ofSeconds(1).toNanos());
            task.tick();
            task.tick();
            assertThat(runs).as("once, after a real wake").hasValue(1);
            assertThat(task.nextDue()).contains(ZonedDateTime.parse("2026-12-11T03:00:00Z"));
        } finally {
            task.stop();
        }
    }

    @Test
    void aWallClockTaskWaitsWhileTheNetworkIsKnownDown() {
        AtomicInteger runs = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-10T03:30:00Z"));
        AtomicLong nanos = new AtomicLong(1_000_000_000L);
        Downtime downtime = JobsModule.downtime(clock, nanos::get);
        DailyTask task =
                DailyTask.at("nightly", runs::incrementAndGet, LocalTime.of(3, 0), clock, Duration.ofDays(9), downtime);
        task.start();
        try {
            clock.set(Instant.parse("2026-12-11T03:01:00Z"));
            nanos.addAndGet(Duration.ofHours(23).plusMinutes(31).toNanos());
            downtime.networkLost("job 01J", "ENOTFOUND");
            task.tick();
            assertThat(runs).hasValue(0);

            clock.advance(Downtime.NETWORK_RETRY);
            nanos.addAndGet(Downtime.NETWORK_RETRY.toNanos());
            task.tick();
            assertThat(runs).hasValue(1);
        } finally {
            task.stop();
        }
    }

    @Test
    void aPeriodicTaskThatFallsDueInADarkWakeRunsOnTheRetryAfterARealWake() {
        AtomicInteger runs = new AtomicInteger();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-10T03:00:00Z"));
        AtomicLong nanos = new AtomicLong(1_000_000_000L);
        Downtime downtime = JobsModule.downtime(clock, nanos::get);
        DailyTask task =
                new DailyTask("prune", runs::incrementAndGet, Duration.ofHours(1), Duration.ofDays(1), downtime);

        downtime.check();
        clock.advance(Duration.ofMinutes(16));
        downtime.check();
        task.fire();
        assertThat(runs).as("not in a DarkWake").hasValue(0);
        task.retryDeferred();
        assertThat(runs).as("still just woken").hasValue(0);

        clock.advance(Downtime.MIN_AWAKE);
        nanos.addAndGet(Downtime.MIN_AWAKE.toNanos());
        task.retryDeferred();
        task.retryDeferred();
        assertThat(runs).as("once, on the retry").hasValue(1);

        task.fire();
        assertThat(runs).as("awake: the period's run goes ahead").hasValue(2);
        task.retryDeferred();
        assertThat(runs).hasValue(2);
    }
}
