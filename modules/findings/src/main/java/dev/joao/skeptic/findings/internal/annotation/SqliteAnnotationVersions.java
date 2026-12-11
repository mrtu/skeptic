package dev.joao.skeptic.findings.internal.annotation;

import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Cheap version tokens for the annotation page's {@code ETag} and the app's re-map cache: they change whenever what a
 * provider would serve may have.
 */
public final class SqliteAnnotationVersions {

    private SqliteAnnotationVersions() {}

    /**
     * The newest sequence number {@code finding_change} handed out: the history triggers write a row for every change
     * to a finding, its anchors, its flow and its pending edits, whatever code made it. The rows are folded into
     * events and deleted, but the table is {@code AUTOINCREMENT}, so {@code sqlite_sequence} never goes back.
     */
    public static Supplier<String> findings(DataSource dataSource) {
        JdbcClient jdbc = JdbcClient.create(dataSource);
        return () -> "c"
                + jdbc.sql("SELECT COALESCE((SELECT seq FROM sqlite_sequence WHERE name = 'finding_change'), 0)")
                        .query(Long.class)
                        .single();
    }
}
