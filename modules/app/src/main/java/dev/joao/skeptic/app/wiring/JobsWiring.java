package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.ModuleSchema;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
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

    /** How long the step events of an ended job are kept: as long as its run directory and so its trace (30 days). */
    static final Duration EVENTS_KEPT = Duration.ofDays(30);

    /**
     * The events kept for good: every ending and outcome, a stage's start, and what the review history pairs a job
     * with. Everything else of an ended job (tool calls, usage, text) goes after {@link #EVENTS_KEPT} (UX4-7).
     */
    static final Set<String> EVENTS_KEPT_FOR_GOOD = Set.of(
            "queued",
            "stage-started",
            "succeeded",
            "failed",
            "needs-attention",
            "aborted",
            "cancelled",
            "interrupted",
            "budget-exceeded",
            "resumed",
            "dismissed",
            "settled",
            "export-outcome",
            "export-skipped",
            "export-started",
            "review-outcome",
            "review-merged",
            "review-superseded",
            "review-file",
            "carry-outcome",
            "ask-outcome",
            "explain-outcome",
            "review-log-entry",
            "since-last-review",
            "index-report");

    /** Prunes the step events of jobs ended {@link #EVENTS_KEPT} ago, once a day, first an hour after the start. */
    @Bean
    DailyTask jobEventPrune(JobEventStream events, Clock clock, Downtime downtime) {
        return new DailyTask(
                "job-event-prune",
                () -> events.prune(clock.instant().minus(EVENTS_KEPT), EVENTS_KEPT_FOR_GOOD),
                Duration.ofHours(1),
                Duration.ofDays(1),
                downtime);
    }

    /** How often the down time compares the monotonic clock with the wall clock, so a wake is dated within it. */
    static final Duration DOWNTIME_TICK = Duration.ofSeconds(10);

    /**
     * The Mac's down times (JOB-2): sleep told from load by {@code System.nanoTime()}, which stops while macOS sleeps,
     * against the {@link Clock}, and network losses the jobs meet, recorded in {@code system_event}. Skeptic never
     * keeps the Mac awake: no power assertion, no {@code caffeinate}, no {@code pmset} change.
     */
    @Bean
    Downtime downtime(DataSource dataSource, Clock clock, MigratedSchema migrated) {
        return JobsModule.downtime(dataSource, clock, System::nanoTime);
    }

    /** Checks the down time every {@link #DOWNTIME_TICK} while the context runs. */
    @Bean
    DowntimeTicker downtimeTicker(Downtime downtime) {
        return new DowntimeTicker(downtime, DOWNTIME_TICK);
    }

    /** Starts and stops the down-time checks with the context. A paused test context stops them, a restart restarts. */
    static final class DowntimeTicker implements SmartLifecycle {
        private final Downtime downtime;
        private final Duration period;
        private volatile @Nullable AutoCloseable ticker;

        DowntimeTicker(Downtime downtime, Duration period) {
            this.downtime = downtime;
            this.period = period;
        }

        @Override
        public synchronized void start() {
            if (ticker == null) {
                ticker = JobsModule.downtimeTicker(downtime, period);
            }
        }

        @Override
        public synchronized void stop() {
            AutoCloseable running = ticker;
            ticker = null;
            if (running != null) {
                try {
                    running.close();
                } catch (Exception e) {
                    log.warn("Could not stop the down-time checks", e);
                }
            }
        }

        @Override
        public boolean isRunning() {
            return ticker != null;
        }
    }

    /** The per-PR-head cap is {@code skeptic.cost-cap} (F5-5), not the ledger's built-in default. */
    @Bean
    CostLedger costLedger(DataSource dataSource, SkepticProperties skeptic, MigratedSchema migrated) {
        return JobsModule.costLedger(dataSource, skeptic.costCap());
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
            Downtime downtime,
            MigratedSchema migrated) {
        // Run time on the monotonic clock, and the user's AI jobs stopped by sleep or a network loss resume after the
        // wake (JOB-2)
        JobQueue queue = JobsModule.queue(dataSource, clock, ids, events, costLedger, downtime);
        handlers.byType().forEach(queue::registerHandler);
        return queue;
    }

    @Bean
    QueueLifecycle jobQueueLifecycle(JobQueue queue, JobHandlers handlers) {
        return new QueueLifecycle(queue, handlers);
    }

    @Bean
    StopProcessesOnClose stopProcessesOnClose(JobQueue queue, ObjectProvider<ProcessOwner> owners) {
        return new StopProcessesOnClose(queue, owners, StopProcessesOnClose.QUEUE_HEAD_START);
    }

    /**
     * Something that starts child processes and stops them all on {@link #close()}, such as {@code ClaudeRunner}
     * (DESIGN §5.5, review X1). Declare one as a bean and the app closes it when the context closes, alongside the
     * queue. {@code close()} must be idempotent.
     */
    @FunctionalInterface
    public interface ProcessOwner extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * When the context closes, before any bean is destroyed: closes the queue, which marks running jobs INTERRUPTED,
     * cancels their handlers and waits for them, and closes every {@link ProcessOwner} once the queue has closed or
     * {@code queueHeadStart} has passed, whichever is first (F5-3). A handler busy in lint or git can keep the queue's
     * close waiting for its whole grace (30 seconds), longer than launchd waits before SIGKILL: {@code claude} must
     * be stopped by then. The head start lets the queue mark the jobs INTERRUPTED before their runs end, so a
     * handler sees a shutdown and not a failed run. A paused test context only stops, it doesn't close, so nothing
     * happens then.
     */
    static final class StopProcessesOnClose implements ApplicationListener<ContextClosedEvent> {
        /** How long the queue closes alone before the process owners are closed too. */
        static final Duration QUEUE_HEAD_START = Duration.ofSeconds(5);

        private final JobQueue queue;
        private final ObjectProvider<ProcessOwner> owners;
        private final Duration queueHeadStart;

        StopProcessesOnClose(JobQueue queue, ObjectProvider<ProcessOwner> owners, Duration queueHeadStart) {
            this.queue = queue;
            this.owners = owners;
            this.queueHeadStart = queueHeadStart;
        }

        @Override
        public void onApplicationEvent(ContextClosedEvent event) {
            log.info("Stopping jobs and their processes");
            Thread closing = Thread.ofPlatform().name("close-job-queue").start(() -> {
                try {
                    queue.close();
                } catch (RuntimeException e) {
                    log.error("Could not close the job queue", e);
                }
            });
            boolean interrupted = false;
            try {
                if (!closing.join(queueHeadStart)) {
                    log.warn("The job queue is still closing after {}: stopping processes alongside", queueHeadStart);
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
            owners.orderedStream().forEach(owner -> {
                try {
                    owner.close();
                } catch (RuntimeException e) {
                    log.error("Could not stop the processes of {}", owner, e);
                }
            });
            while (closing.isAlive()) {
                try {
                    closing.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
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
