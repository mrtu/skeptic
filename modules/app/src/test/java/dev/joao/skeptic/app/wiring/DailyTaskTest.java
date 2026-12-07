package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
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
