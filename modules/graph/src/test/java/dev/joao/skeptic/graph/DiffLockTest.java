package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Wave UXa review, F22-5 and F22-8: a call waiting for another's whole-commit diff of the pair waited without end and
 * without an interrupt, outside its time, and a diff cut at its time was read again by every waiter and every repeat.
 */
class DiffLockTest {
    static final String HOT = "x.H#hot()";

    InMemoryCodeFacts memory = new InMemoryCodeFacts();
    CountingCodeFacts counted = new CountingCodeFacts(memory);

    @BeforeEach
    void commits() {
        for (var commit : List.of(C, D)) {
            InMemoryCodeFacts.CommitFacts at = memory.at(commit).method(HOT, "H.java", 1, 3);
            for (int i = 1; i <= 10; i++) {
                at.method("x.H#c" + i + "()", "H.java", 10 * i, 10 * i + 5)
                        .call("x.H#c" + i + "()", HOT, "H.java", 10 * i + 1);
            }
        }
        memory.at(C).call("x.H#c2()", "x.H#c3()", "H.java", 22);
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    static GraphLimits limits(Duration maxTime) {
        return new GraphLimits(16, 1_000, 1_000, 2_000_000, maxTime);
    }

    @Test
    void aDiffCutAtItsTimeIsAnsweredAgainForAWhileNotReadAgain() {
        counted.slowBulkReads(Duration.ofMillis(150));
        GraphCodeIntel intel = new GraphCodeIntel(counted, limits(Duration.ofMillis(100)));

        GraphDiff first = intel.graphDiff(D, C, Optional.empty());
        int reads = counted.calls("referencesOfKinds");
        GraphDiff again = intel.reading(counted).graphDiff(D, C, Optional.empty());

        assertThat(first.truncated()).as("cut at its time").isTrue();
        assertThat(again).isEqualTo(first);
        assertThat(counted.calls("referencesOfKinds")).as("not read again").isEqualTo(reads);
        assertThat(GraphCodeIntel.CUT_DIFF_KEPT).isLessThanOrEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aWaiterGivesUpWithinItsOwnTimeAndSaysTheDiffIsCut() throws Exception {
        // The computing call reads for 2 s, in one bulk read its deadline can't stop
        counted.slowBulkReads(Duration.ofSeconds(2));
        GraphCodeIntel intel = new GraphCodeIntel(counted, limits(Duration.ofMillis(300)));
        CompletableFuture<GraphDiff> computing =
                CompletableFuture.supplyAsync(() -> intel.graphDiff(D, C, Optional.empty()));
        Thread.sleep(100);

        long start = System.nanoTime();
        GraphDiff waited = intel.graphDiff(D, C, Optional.empty());
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(waited.truncated()).isTrue();
        assertThat(waited.added()).isEmpty();
        assertThat(waited.removed()).isEmpty();
        assertThat(took).as("its own time, not the other call's").isLessThan(Duration.ofMillis(1_500));
        assertThat(computing.get(30, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void aWaiterStopsOnAnInterrupt() throws Exception {
        counted.slowBulkReads(Duration.ofSeconds(2));
        GraphCodeIntel intel = new GraphCodeIntel(counted, limits(Duration.ofSeconds(20)));
        CompletableFuture<GraphDiff> computing =
                CompletableFuture.supplyAsync(() -> intel.graphDiff(D, C, Optional.empty()));
        Thread.sleep(100);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread waiter = Thread.ofPlatform().start(() -> {
            try {
                intel.graphDiff(D, C, Optional.empty());
            } catch (RuntimeException e) {
                thrown.set(e);
            }
        });
        Thread.sleep(100);

        long start = System.nanoTime();
        waiter.interrupt();
        waiter.join(Duration.ofSeconds(1));

        assertThat(waiter.isAlive()).as("stopped waiting").isFalse();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        assertThat(thrown.get()).isInstanceOf(CancellationException.class);
        assertThat(computing.get(30, TimeUnit.SECONDS)).isNotNull();
    }
}
