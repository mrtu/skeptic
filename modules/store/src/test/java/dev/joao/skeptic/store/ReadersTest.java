package dev.joao.skeptic.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A pool of read connections (APP4-1): WAL readers do not block each other, so a hover never waits behind an agent's
 * long search, and a read that finds every connection busy fails fast instead of after 30 seconds.
 */
class ReadersTest {

    @TempDir
    Path temp;

    @Test
    void aSecondReaderIsServedWhileTheFirstHoldsAReadTransaction() throws Exception {
        Path file = temp.resolve("index.db");
        try (HikariDataSource writes = SqliteDataSources.open(file);
                HikariDataSource reads = SqliteDataSources.openReaders(file, 2, Duration.ofMillis(500))) {
            try (Connection w = writes.getConnection();
                    Statement s = w.createStatement()) {
                s.execute("CREATE TABLE t (x INTEGER)");
                s.execute("INSERT INTO t VALUES (1)");
            }
            try (Connection held = reads.getConnection();
                    Statement s = held.createStatement()) {
                s.execute("BEGIN DEFERRED");
                s.executeQuery("SELECT count(*) FROM t").close();

                long start = System.nanoTime();
                try (Connection other = reads.getConnection();
                        Statement q = other.createStatement();
                        var rs = q.executeQuery("SELECT x FROM t")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getInt(1)).isEqualTo(1);
                }
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
                s.execute("ROLLBACK");
            }
        }
    }

    @Test
    void aReadThatFindsEveryConnectionBusyFailsWithinTheTimeout() throws Exception {
        Path file = temp.resolve("busy.db");
        try (HikariDataSource reads = SqliteDataSources.openReaders(file, 1, Duration.ofMillis(300));
                Connection held = reads.getConnection()) {
            assertThat(held.isValid(1)).isTrue();
            long start = System.nanoTime();

            assertThatThrownBy(reads::getConnection).isInstanceOf(SQLTransientConnectionException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    void readersAreAPoolOfTheGivenSizeWithTheGivenTimeout() {
        try (HikariDataSource reads =
                SqliteDataSources.openReaders(temp.resolve("size.db"), 4, Duration.ofSeconds(2))) {
            assertThat(reads.getMaximumPoolSize()).isEqualTo(4);
            assertThat(reads.getConnectionTimeout()).isEqualTo(2_000);
            assertThat(reads.getPoolName()).isEqualTo("sqlite-size.db-reads");
        }
    }
}
