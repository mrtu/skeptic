package db.findings;

import dev.joao.skeptic.findings.internal.events.EventBackfill;
import java.time.Clock;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * THR-1: the history of the findings stored before V12, as backfilled events (finding-threads §4.1). Flyway finds Java
 * migrations in the package of the module's location ({@code classpath:db/findings}), hence the package. The work is
 * {@link EventBackfill}, idempotent. The wall clock dates only a finding no record dates.
 */
public class V13__finding_history_backfill extends BaseJavaMigration {

    @Override
    public void migrate(Context context) {
        SingleConnectionDataSource connection = new SingleConnectionDataSource(context.getConnection(), true);
        EventBackfill.run(JdbcClient.create(connection), Clock.systemUTC());
    }
}
