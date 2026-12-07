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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * When the app stops, the queue is closed and then every process owner such as {@code ClaudeRunner} (review of
 * wave 2b, X1 and C2), before any bean is destroyed. A context that only stops, as a paused test context does,
 * leaves them running.
 */
class StopProcessesOnCloseTest {
    private static final List<String> CLOSED = new CopyOnWriteArrayList<>();

    @Configuration(proxyBeanMethods = false)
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
            return new JobsWiring.StopProcessesOnClose(queue, owners);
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

    private static final class RecordingQueue implements JobQueue {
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
