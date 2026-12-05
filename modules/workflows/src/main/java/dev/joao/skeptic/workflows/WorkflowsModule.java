package dev.joao.skeptic.workflows;

import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.workflows.internal.snapshot.SqlitePrSnapshots;
import javax.sql.DataSource;

/** The workflows module's schema and the factories for its SQLite stores. */
public final class WorkflowsModule {
    /** Migrates after jobs (10), whose tables it may reference. */
    public static final ModuleSchema SCHEMA = new ModuleSchema("workflows", 20);

    private WorkflowsModule() {}

    /** PR snapshots stored per (PR, head). */
    public static PrSnapshots prSnapshots(DataSource dataSource) {
        return new SqlitePrSnapshots(dataSource);
    }
}
