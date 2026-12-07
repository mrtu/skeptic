package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.jobs.internal.CostLedgerImpl;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.jobs.internal.JobQueueImpl;
import dev.joao.skeptic.store.ModuleSchema;
import java.math.BigDecimal;
import java.time.Clock;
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

    /** The job queue. Register handlers, then {@link JobQueue#start()}. Close it to stop the workers. */
    public static JobQueue queue(
            DataSource dataSource, Clock clock, UlidGenerator ids, JobEvents events, CostLedger costLedger) {
        return new JobQueueImpl(dataSource, clock, ids, events, costLedger);
    }
}
