package dev.joao.skeptic.findings.testing;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Writes test rows as a recorded operation, so {@link NoUnattributedEvents} lets them be. */
public final class History {
    /** The reason every seeded event gives. */
    public static final String SEEDED = "seeded by the test";

    private static final Clock SEEDS = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    private History() {}

    /**
     * Runs {@code rows} in one transaction and one event scope, as Skeptic's ({@code SYSTEM}) {@code operation}: each
     * finding it creates gets a {@code CREATED} event, each it changes one {@code operation} event.
     */
    public static void seed(DataSource dataSource, EventOperation operation, Consumer<JdbcClient> rows) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        EventScopes scopes = new EventScopes(jdbc, new UlidGenerator(SEEDS));
        new TransactionTemplate(new DataSourceTransactionManager(dataSource))
                .executeWithoutResult(status ->
                        scopes.within(EventSpec.of(Actor.system(), operation).reason(SEEDED), scope -> {
                            rows.accept(jdbc);
                            return true;
                        }));
    }

    /** {@link #seed(DataSource, EventOperation, Consumer)} as a {@code MERGED}. */
    public static void seed(DataSource dataSource, Consumer<JdbcClient> rows) {
        seed(dataSource, EventOperation.MERGED, rows);
    }
}
