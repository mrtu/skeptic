package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.store.SqliteDataSources;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link SqliteCodeFacts} over a pool of read connections (APP4-1): a short read answers while a long query holds its
 * snapshot, and a read that finds every connection busy says so at once, as {@link IndexBusyException}, never after a
 * 30 second wait and never as an empty answer.
 */
class ReadPoolTest {

    private static final CommitSha A = IndexFixture.sha('a');

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @BeforeEach
    void open() {
        fixture = new IndexFixture(temp);
        fixture.index(A, Map.of("p/Q.java", """
                        package p;
                        class Q {
                            @org.junit.jupiter.api.Test void checks() { target(); }
                            @Test void named() {}
                            @TestInstance void notATest() {}
                            @Override public String toString() { return ""; }
                            void target() {}
                        }
                        """));
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    @Test
    void aReadAnswersWhileAnotherQueryHoldsItsSnapshot() throws Exception {
        try (HikariDataSource reads =
                SqliteDataSources.openReaders(fixture.database.file(), 2, Duration.ofSeconds(5))) {
            SqliteCodeFacts facts = new SqliteCodeFacts(reads);
            CountDownLatch holding = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CompletableFuture<Boolean> longQuery = CompletableFuture.supplyAsync(() -> facts.snapshot(f -> {
                f.status(A);
                holding.countDown();
                try {
                    return release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }));
            try {
                assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
                long start = System.nanoTime();

                assertThat(facts.status(A)).isPresent();
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
            } finally {
                release.countDown();
            }
            assertThat(longQuery.get(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void aReadThatFindsEveryConnectionBusyIsIndexBusy() throws Exception {
        try (HikariDataSource reads =
                SqliteDataSources.openReaders(fixture.database.file(), 1, Duration.ofMillis(300))) {
            SqliteCodeFacts facts = new SqliteCodeFacts(reads);
            CountDownLatch holding = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CompletableFuture<Void> longQuery = CompletableFuture.runAsync(() -> facts.snapshot(f -> {
                holding.countDown();
                try {
                    return release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }));
            try {
                assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

                assertThatThrownBy(() -> facts.status(A)).isInstanceOf(IndexBusyException.class);
                assertThatThrownBy(() -> facts.snapshot(f -> f.status(A))).isInstanceOf(IndexBusyException.class);
            } finally {
                release.countDown();
            }
            longQuery.get(10, TimeUnit.SECONDS);
            assertThat(facts.status(A)).as("free again once the query ends").isPresent();
        }
    }

    @Test
    void methodsAnnotatedMatchTheSimpleNameWrittenOrResolved() {
        assertThat(fixture.facts().methodsAnnotated(A, Set.of("Test")))
                .extracting(SymbolFact::name)
                .containsExactly("checks", "named");
        assertThat(fixture.facts().methodsAnnotated(A, Set.of("Override")))
                .extracting(SymbolFact::name)
                .containsExactly("toString");
        assertThat(fixture.facts().methodsAnnotated(A, Set.of())).isEmpty();
    }
}
