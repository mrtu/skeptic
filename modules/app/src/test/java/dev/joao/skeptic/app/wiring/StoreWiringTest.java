package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.SchemaMigrator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class StoreWiringTest {

    @Test
    void migratesModulesInDependencyOrder() {
        // Create in-memory database
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite::memory:");
        dataSource.setMaximumPoolSize(1);

        // Define two test modules with order: modulea first, then moduleb
        List<ModuleSchema> schemas = List.of(new ModuleSchema("modulea", 1), new ModuleSchema("moduleb", 2));

        // Run migrations
        SchemaMigrator.migrate(dataSource, schemas);

        // Verify both history tables exist
        JdbcClient client = JdbcClient.create(dataSource);
        assertThat(tableExists(client, "flyway_modulea"))
                .as("modulea history table")
                .isTrue();
        assertThat(tableExists(client, "flyway_moduleb"))
                .as("moduleb history table")
                .isTrue();

        // Verify migrations ran
        assertThat(tableExists(client, "table_a")).as("table_a from modulea").isTrue();
        assertThat(tableExists(client, "table_b")).as("table_b from moduleb").isTrue();

        // Verify migrations are recorded
        assertThat(migrationCount(client, "flyway_modulea"))
                .as("modulea migrations")
                .isEqualTo(1);
        assertThat(migrationCount(client, "flyway_moduleb"))
                .as("moduleb migrations")
                .isEqualTo(1);

        dataSource.close();
    }

    @Test
    void skipsModulesWithNoMigrations() {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite::memory:");
        dataSource.setMaximumPoolSize(1);

        // Module that doesn't exist in resources
        List<ModuleSchema> schemas = List.of(new ModuleSchema("nonexistent", 1));

        // Should not throw, just skip
        SchemaMigrator.migrate(dataSource, schemas);

        // Baseline migration (V0) is created but no actual migrations
        JdbcClient client = JdbcClient.create(dataSource);
        assertThat(tableExists(client, "flyway_nonexistent"))
                .as("history table created")
                .isTrue();

        dataSource.close();
    }

    private boolean tableExists(JdbcClient client, String tableName) {
        Integer count = client.sql("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?")
                .param(tableName)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    private int migrationCount(JdbcClient client, String historyTable) {
        // Count non-baseline migrations (version > 0)
        Integer count = client.sql("SELECT COUNT(*) FROM " + historyTable + " WHERE success=1 AND version != '0'")
                .query(Integer.class)
                .single();
        return count != null ? count : 0;
    }
}
