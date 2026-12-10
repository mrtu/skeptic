package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.jobs.internal.CostLedgerImpl;
import dev.joao.skeptic.jobs.internal.DowntimeImpl;
import dev.joao.skeptic.jobs.internal.DowntimeTicker;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.jobs.internal.JobQueueImpl;
import dev.joao.skeptic.store.ModuleSchema;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.LongSupplier;
import javax.sql.DataSource;

/** The jobs module's schema and the factories for its SQLite implementations. */
public final class JobsModule {
    public static final ModuleSchema SCHEMA = new ModuleSchema("jobs", 10);

    private JobsModule() {}

    /** Job events stored in {@code job_event}, readable and followable. */
    public static JobEventStream events(DataSource dataSource, Clock clock) {
        return new JobEventsImpl(dataSource, clock);
    }

    /** The per-PR cost ledger (DESIGN §5.6) with the default cap of 30 USD per PR head. */
    public static CostLedger costLedger(DataSource dataSource) {
        return new CostLedgerImpl(dataSource);
    }

    /**
     * The per-PR cost ledger (DESIGN §5.6) with {@code capUsd} per PR head ({@code skeptic.cost-cap}).
     *
     * @throws IllegalArgumentException when the cap is not positive
     */
    public static CostLedger costLedger(DataSource dataSource, BigDecimal capUsd) {
        return new CostLedgerImpl(dataSource, capUsd);
    }

    /**
     * The Mac's down times (JOB-2) over the wall clock and a monotonic source ({@code System::nanoTime} in the app,
     * which stops while the Mac sleeps), recording sleeps and network losses in {@code system_event}.
     */
    public static Downtime downtime(DataSource dataSource, Clock clock, LongSupplier nanos) {
        return new DowntimeImpl(clock, nanos, Optional.of(dataSource));
    }

    /** {@link #downtime(DataSource, Clock, LongSupplier)} that records nothing. */
    public static Downtime downtime(Clock clock, LongSupplier nanos) {
        return new DowntimeImpl(clock, nanos, Optional.empty());
    }

    /** Checks {@code downtime} every {@code period} of monotonic time on a thread of its own, until closed. */
    public static AutoCloseable downtimeTicker(Downtime downtime, Duration period) {
        return new DowntimeTicker(downtime, period);
    }

    /** The job queue. Register handlers, then {@link JobQueue#start()}. Close it to stop the workers. */
    public static JobQueue queue(
            DataSource dataSource, Clock clock, UlidGenerator ids, JobEvents events, CostLedger costLedger) {
        return new JobQueueImpl(dataSource, clock, ids, events, costLedger);
    }

    /**
     * The job queue, measuring run time on {@code downtime}'s monotonic source and resuming the user's AI jobs the
     * Mac's down time stopped once it is available again (JOB-2).
     */
    public static JobQueue queue(
            DataSource dataSource,
            Clock clock,
            UlidGenerator ids,
            JobEvents events,
            CostLedger costLedger,
            Downtime downtime) {
        return new JobQueueImpl(dataSource, clock, ids, events, costLedger, JobQueueImpl.DEFAULT_CLOSE_GRACE, downtime);
    }
}
