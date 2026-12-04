package dev.joao.skeptic.store;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Opens SQLite files the way every Skeptic database is opened (DEVELOPMENT.md, Database). */
public final class SqliteDataSources {

    private SqliteDataSources() {}

    /**
     * The JDBC URL for a database file: WAL, a 5 s busy timeout, foreign keys on, and IMMEDIATE transactions,
     * so a transaction that reads and then writes takes the write lock up front instead of failing with
     * {@code SQLITE_BUSY_SNAPSHOT}.
     */
    public static String url(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath()
                + "?journal_mode=WAL&busy_timeout=5000&foreign_keys=on&transaction_mode=IMMEDIATE";
    }

    /**
     * A pool of one connection. SQLite allows a single writer, so one connection avoids {@code SQLITE_BUSY}.
     * Creates the parent directories, which SQLite doesn't.
     */
    public static HikariDataSource open(Path file) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url(file));
        config.setMaximumPoolSize(1);
        config.setPoolName("sqlite-" + file.getFileName());
        return new HikariDataSource(config);
    }
}
