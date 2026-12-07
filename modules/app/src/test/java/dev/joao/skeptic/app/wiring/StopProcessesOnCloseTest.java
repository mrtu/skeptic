package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.StageResult;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

/**
 * When the app stops, the queue is closed and every process owner such as {@code ClaudeRunner} (review of wave 2b,
 * X1 and C2), before any bean is destroyed: the owners once the queue has closed, or after the queue's head start if
 * it is still closing (F5-3). A context that only stops, as a paused test context does, leaves them running.
 */
class StopProcessesOnCloseTest {
    private static final List<String> CLOSED = new CopyOnWriteArrayList<>();

    /** Bean methods in lite mode, not a {@code @Configuration}: the app's component scan must not pick it up. */
    static class Beans {
        @Bean(destroyMethod = "")
        JobQueue queue() {
            return new RecordingQueue();
        }

        @Bean(destroyMethod = "")
        JobsWiring.ProcessOwner claude() {
            return () -> CLOSED.add("claude");
        }

        @Bean(destroyMethod = "")
        JobsWiring.ProcessOwner failing() {
            return () -> {
                CLOSED.add("failing");
                throw new IllegalStateException("already gone");
            };
        }

        @Bean(destroyMethod = "")
        JobsWiring.StopProcessesOnClose stop(JobQueue queue, ObjectProvider<JobsWiring.ProcessOwner> owners) {
            return new JobsWiring.StopProcessesOnClose(queue, owners, Duration.ofMinutes(1));
        }

        @Bean(destroyMethod = "destroy")
        Destroyed destroyed() {
            return new Destroyed();
        }
    }

    /** Records when the beans are destroyed, which must come after the processes are stopped. */
    static final class Destroyed {
        void destroy() {
            CLOSED.add("beans destroyed");
        }
    }

    @Test
    void closingTheContextClosesTheQueueThenEveryProcessOwnerBeforeBeansAreDestroyed() {
        CLOSED.clear();
        new ApplicationContextRunner().withUserConfiguration(Beans.class).run(context -> {
            context.stop();
            assertThat(CLOSED).as("a stop is not a close").isEmpty();
            context.start();
        });

        assertThat(CLOSED).startsWith("queue").contains("claude", "failing").endsWith("beans destroyed");
    }

    /** A queue whose close waits for a handler that is in lint or git, not in a cancellable wait. Lite mode. */
    static class SlowQueue {
        static final CountDownLatch CLAUDE_STOPPED = new CountDownLatch(1);

        @Bean(destroyMethod = "")
        JobQueue queue() {
            return new RecordingQueue() {
                @Override
                public void close() {
                    CLOSED.add("queue closing");
                    try {
                        // The bound stands for the queue's close grace. A test that passes never waits for it
                        boolean stopped = CLAUDE_STOPPED.await(30, TimeUnit.SECONDS);
                        CLOSED.add(stopped ? "queue closed" : "queue gave up waiting");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
        }

        @Bean(destroyMethod = "")
        JobsWiring.ProcessOwner claude() {
            return () -> {
                CLOSED.add("claude");
                CLAUDE_STOPPED.countDown();
            };
        }

        @Bean(destroyMethod = "")
        JobsWiring.StopProcessesOnClose stop(JobQueue queue, ObjectProvider<JobsWiring.ProcessOwner> owners) {
            return new JobsWiring.StopProcessesOnClose(queue, owners, Duration.ofMillis(50));
        }

        @Bean(destroyMethod = "destroy")
        Destroyed destroyed() {
            return new Destroyed();
        }
    }

    /**
     * F5-3: a queue that is slow to close doesn't hold back the process owners past its head start, so
     * {@code claude} is stopped well before launchd's kill. Before the fix the owners waited for the whole close.
     */
    @Test
    void aQueueStillClosingAfterItsHeadStartDoesNotHoldBackTheProcessOwners() {
        CLOSED.clear();
        new ApplicationContextRunner().withUserConfiguration(SlowQueue.class).run(context -> {});

        assertThat(CLOSED).containsExactly("queue closing", "claude", "queue closed", "beans destroyed");
    }

    @Test
    void theAppWaitsAtMostFiveSecondsForTheQueueBeforeStoppingProcesses() {
        assertThat(JobsWiring.StopProcessesOnClose.QUEUE_HEAD_START)
                .isPositive()
                .isLessThanOrEqualTo(Duration.ofSeconds(5));
    }

    private static class RecordingQueue implements JobQueue {
        @Override
        public Enqueued submit(EnqueueRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Job> findById(JobId id) {
            return Optional.empty();
        }

        @Override
        public List<Job> list(JobFilter filter) {
            return List.of();
        }

        @Override
        public List<Job> latest(JobFilter filter, int limit) {
            return List.of();
        }

        @Override
        public boolean cancel(JobId id) {
            return false;
        }

        @Override
        public boolean resume(JobId id) {
            return false;
        }

        @Override
        public List<StageResult> stages(JobId id) {
            return List.of();
        }

        @Override
        public void registerHandler(JobType type, JobHandler handler) {}

        @Override
        public void start() {}

        @Override
        public void close() {
            CLOSED.add("queue");
        }
    }
}
