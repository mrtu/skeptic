package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.ModuleSchema;
import java.time.Clock;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationListener;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;

/**
 * The job queue (DESIGN §5): events, cost ledger and queue over {@code skeptic.db}. Every
 * {@link JobHandlers.Registration} bean is registered before the queue starts. The queue starts when the context
 * starts and is closed when the context closes, which marks running jobs INTERRUPTED.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class JobsWiring {

    @Bean
    ModuleSchema jobsSchema() {
        return JobsModule.SCHEMA;
    }

    @Bean
    JobEventStream jobEvents(DataSource dataSource, Clock clock, MigratedSchema migrated) {
        return JobsModule.events(dataSource, clock);
    }

    @Bean
    CostLedger costLedger(DataSource dataSource, MigratedSchema migrated) {
        return JobsModule.costLedger(dataSource);
    }

    @Bean
    JobHandlers jobHandlers(ObjectProvider<JobHandlers.Registration> registrations) {
        return JobHandlers.of(registrations.orderedStream().toList());
    }

    @Bean(destroyMethod = "close")
    JobQueue jobQueue(
            DataSource dataSource,
            Clock clock,
            UlidGenerator ids,
            JobEventStream events,
            CostLedger costLedger,
            JobHandlers handlers,
            MigratedSchema migrated) {
        JobQueue queue = JobsModule.queue(dataSource, clock, ids, events, costLedger);
        handlers.byType().forEach(queue::registerHandler);
        return queue;
    }

    @Bean
    QueueLifecycle jobQueueLifecycle(JobQueue queue, JobHandlers handlers) {
        return new QueueLifecycle(queue, handlers);
    }

    @Bean
    StopProcessesOnClose stopProcessesOnClose(JobQueue queue, ObjectProvider<ProcessOwner> owners) {
        return new StopProcessesOnClose(queue, owners);
    }

    /**
     * Something that starts child processes and stops them all on {@link #close()}, such as {@code ClaudeRunner}
     * (DESIGN §5.5, review X1). Declare one as a bean and the app closes it when the context closes, after the
     * queue.
     *
     * <p>Hook for FIX-6: {@code ReviewWiring} registers {@code ClaudeRunner::close} once FIX-4's
     * {@code ClaudeRunner.close()} is merged.
     */
    @FunctionalInterface
    public interface ProcessOwner extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * When the context closes, before any bean is destroyed: closes the queue, which marks running jobs INTERRUPTED,
     * cancels their handlers and waits for them, then closes every {@link ProcessOwner}. A paused test context only
     * stops, it doesn't close, so nothing happens then.
     */
    static final class StopProcessesOnClose implements ApplicationListener<ContextClosedEvent> {
        private final JobQueue queue;
        private final ObjectProvider<ProcessOwner> owners;

        StopProcessesOnClose(JobQueue queue, ObjectProvider<ProcessOwner> owners) {
            this.queue = queue;
            this.owners = owners;
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            log.info("Stopping jobs and their processes");
            queue.close();
            owners.orderedStream().forEach(owner -> {
                try {
                    owner.close();
                } catch (RuntimeException e) {
                    log.error("Could not stop the processes of {}", owner, e);
                }
            });
        }
    }

    /** Starts the workers once every bean exists, and stops them before the data source closes. */
    static final class QueueLifecycle implements SmartLifecycle {
        private final JobQueue queue;
        private final JobHandlers handlers;
        private volatile boolean running;

        QueueLifecycle(JobQueue queue, JobHandlers handlers) {
            this.queue = queue;
            this.handlers = handlers;
        }

        @Override
        public void start() {
            log.info(
                    "Starting the job queue with handlers for {}",
                    handlers.byType().keySet());
            queue.start();
            running = true;
        }

        /**
         * A closed queue can't start again, and the test context cache stops and restarts contexts. So stopping
         * leaves the workers alone, and the queue is closed when the context closes ({@code destroyMethod}),
         * before the data source it depends on.
         */
        @Override
        public void stop() {
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }
}
