package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.testing.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
}
