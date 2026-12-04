package dev.joao.skeptic.store;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * A fresh SQLite database for one test, migrated with the given module schemas. Files go under the build's
 * test-data directory ({@code skeptic.test-data}), which Gradle empties before each run.
 */
public final class TestDatabase implements AutoCloseable {

    private final HikariDataSource dataSource;
    private final Path file;

    private TestDatabase(HikariDataSource dataSource, Path file) {
        this.dataSource = dataSource;
        this.file = file;
    }

    public static TestDatabase create(ModuleSchema... schemas) {
        String base = System.getProperty("skeptic.test-data", System.getProperty("java.io.tmpdir") + "/skeptic-test");
        Path file = Path.of(base, "db", UUID.randomUUID() + ".db");
        HikariDataSource dataSource = SqliteDataSources.open(file);
        SchemaMigrator.migrate(dataSource, List.of(schemas));
        return new TestDatabase(dataSource, file);
    }

    public DataSource dataSource() {
        return dataSource;
    }

    public JdbcClient jdbc() {
        return JdbcClient.create(dataSource);
    }

    public Path file() {
        return file;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
