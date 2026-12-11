package dev.joao.skeptic.findings.events;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.store.TestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * THR-1's spike, kept (finding-threads §4.1): on the project's sqlite-jdbc, an {@code AFTER UPDATE} trigger on a
 * main-schema table reads a row another statement of the same transaction wrote to a scope table, and {@code
 * json_object} and {@code json_extract} are built in. The event log stands on both.
 */
class TriggerSpikeTest {
    private final TestDatabase db = TestDatabase.create();

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void aTriggerReadsTheScopeRowOfItsOwnTransactionAndWritesJson() throws SQLException {
        try (Connection c = db.dataSource().getConnection();
                Statement s = c.createStatement()) {
            s.execute("CREATE TABLE item (id INTEGER PRIMARY KEY, name TEXT NOT NULL)");
            s.execute("CREATE TABLE scope (id INTEGER PRIMARY KEY, who TEXT NOT NULL)");
            s.execute("CREATE TABLE captured (scope_id INTEGER, old_json TEXT, new_json TEXT)");
            s.execute("""
                    CREATE TRIGGER item_after_update AFTER UPDATE ON item
                    BEGIN
                        INSERT INTO captured (scope_id, old_json, new_json)
                        VALUES ((SELECT id FROM scope ORDER BY id DESC LIMIT 1),
                            json_object('id', OLD.id, 'name', OLD.name),
                            json_object('id', NEW.id, 'name', NEW.name));
                    END
                    """);
            s.execute("INSERT INTO item (id, name) VALUES (1, 'before')");

            c.setAutoCommit(false);
            s.execute("INSERT INTO scope (id, who) VALUES (42, 'joao')");
            s.execute("UPDATE item SET name = 'after' WHERE id = 1");
            s.execute("DELETE FROM scope");
            c.commit();
            c.setAutoCommit(true);

            try (ResultSet rs = s.executeQuery("""
                    SELECT scope_id, json_extract(old_json, '$.name'), json_extract(new_json, '$.name')
                    FROM captured
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(42);
                assertThat(rs.getString(2)).isEqualTo("before");
                assertThat(rs.getString(3)).isEqualTo("after");
                assertThat(rs.next()).isFalse();
            }
            // Outside a scope the trigger still fires, with no scope: what the sweep finds
            s.execute("UPDATE item SET name = 'raw' WHERE id = 1");
            try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM captured WHERE scope_id IS NULL")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(1);
            }
        }
    }
}
