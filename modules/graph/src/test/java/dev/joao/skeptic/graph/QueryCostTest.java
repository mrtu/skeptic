package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Limits that bound the work, not only the output (F18-4), and long searches that stop when their thread is
 * interrupted, so a timed-out tool call gives its read connection back (APP4-1).
 */
class QueryCostTest {
    static final String HOT = "x.H#hot()";
    static final int LIMIT = 3;

    InMemoryCodeFacts memory = new InMemoryCodeFacts();
    CountingCodeFacts counted = new CountingCodeFacts(memory);
    GraphCodeIntel intel = new GraphCodeIntel(counted, new GraphLimits(16, LIMIT, 1_000));

    @BeforeEach
    void commits() {
        for (var commit : List.of(C, D)) {
            InMemoryCodeFacts.CommitFacts at = memory.at(commit).method(HOT, "H.java", 1, 3);
            for (int i = 1; i <= 10; i++) {
                at.method("x.H#c" + i + "()", "H.java", 10 * i, 10 * i + 5)
                        .call("x.H#c" + i + "()", HOT, "H.java", 10 * i + 1);
            }
            at.entryPoint("x.H#c1()", EntryPointKind.MAIN, "Main H");
        }
        memory.at(C).call("x.H#c2()", "x.H#c3()", "H.java", 22);
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void referencesAreReadOnePastTheLimitNotAll() {
        var found = intel.searchReferences(C, s(HOT));

        assertThat(found.references()).hasSize(LIMIT);
        assertThat(found.truncated()).isTrue();
        assertThat(counted.calls("referencesToLimited")).isEqualTo(1);
        assertThat(counted.calls("referencesTo")).as("every reference read").isZero();
    }

    @Test
    void parallelFirstCallsOfAWholeCommitDiffComputeItOnce() throws Exception {
        counted.slowBulkReads(Duration.ofMillis(150));
        int callers = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<GraphDiff>> diffs = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(callers)) {
            for (int i = 0; i < callers; i++) {
                diffs.add(pool.submit(() -> {
                    start.await();
                    return intel.graphDiff(D, C, Optional.empty());
                }));
            }
            start.countDown();
            GraphDiff first = diffs.getFirst().get();
            for (Future<GraphDiff> diff : diffs) {
                assertThat(diff.get()).isEqualTo(first);
            }
        }

        assertThat(counted.calls("referencesOfKinds"))
                .as("both commits read by one caller only")
                .isEqualTo(2);
        // Wave M3b review, NX-1: the callers that wait for the first take no read connection while they wait
        assertThat(counted.mostSnapshotsOpen()).as("snapshots open at once").isEqualTo(1);
    }

    /**
     * Wave M3b review, N20-2: only the MCP runner interrupts, so a REST search, or a diff whose call already timed out,
     * read on to the end. Past its time a search ends, cut, and says so.
     */
    @Test
    void aSearchPastItsTimeEndsTruncated() {
        GraphCodeIntel late =
                new GraphCodeIntel(counted, new GraphLimits(16, 1_000, 1_000, 2_000_000, Duration.ofNanos(1)));

        var callers = late.searchCallers(C, s(HOT), 3);
        var paths = late.searchPaths(C, s(HOT), 3);
        GraphDiff whole = late.graphDiff(D, C, Optional.empty());
        GraphDiff ofOne = late.graphDiff(D, C, Optional.of(s(HOT)));

        assertThat(callers.truncated()).isTrue();
        assertThat(callers.sites()).hasSizeLessThan(10);
        assertThat(paths.truncated()).isTrue();
        assertThat(whole.truncated()).isTrue();
        assertThat(ofOne.truncated()).isTrue();
        GraphCodeIntel inTime =
                new GraphCodeIntel(counted, new GraphLimits(16, 1_000, 1_000, 2_000_000, Duration.ofMinutes(1)));
        assertThat(inTime.searchCallers(C, s(HOT), 3).truncated()).isFalse();
        assertThat(inTime.graphDiff(D, C, Optional.empty()).truncated()).isFalse();
    }

    @Test
    void theDefaultTimeIsWithinAToolCallsTimeout() {
        assertThat(GraphLimits.DEFAULT.maxTime()).isPositive().isLessThan(Duration.ofSeconds(30));
    }

    /**
     * N20-2: the interrupt was checked when the count of distinct edges hit a multiple of 1,024, so a commit whose
     * edges repeat was never checked again. Edges offered are counted now.
     */
    @Test
    void aWholeCommitDiffOfRepeatedEdgesStillStopsOnAnInterrupt() {
        dev.joao.skeptic.core.code.ReferenceFact one =
                memory.references(C).findFirst().orElseThrow();
        CodeFacts repeating = (CodeFacts) java.lang.reflect.Proxy.newProxyInstance(
                CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, (proxy, method, args) -> {
                    if (method.getName().equals("references") && args.length == 2) {
                        java.util.concurrent.atomic.AtomicInteger read =
                                new java.util.concurrent.atomic.AtomicInteger();
                        return java.util.stream.Stream.generate(() -> one)
                                .limit(5_000)
                                .peek(r -> {
                                    if (read.incrementAndGet() == 10) {
                                        Thread.currentThread().interrupt();
                                    }
                                });
                    }
                    if (method.isDefault() && !method.getName().equals("snapshot")) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    if (method.getName().equals("snapshot")) {
                        @SuppressWarnings("unchecked")
                        java.util.function.Function<CodeFacts, Object> query =
                                (java.util.function.Function<CodeFacts, Object>) args[0];
                        return query.apply((CodeFacts) proxy);
                    }
                    try {
                        return method.invoke(memory, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });

        assertThatThrownBy(() -> new GraphCodeIntel(repeating, GraphLimits.DEFAULT).graphDiff(D, C, Optional.empty()))
                .isInstanceOf(CancellationException.class);
    }

    @Test
    void anInterruptedCallerSearchStops() {
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> intel.searchCallers(C, s(HOT), 3)).isInstanceOf(CancellationException.class);
        assertThat(Thread.currentThread().isInterrupted())
                .as("the interrupt is kept")
                .isTrue();
    }

    @Test
    void anInterruptedPathSearchStops() {
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> intel.searchPaths(C, s(HOT), 3)).isInstanceOf(CancellationException.class);
    }

    @Test
    void anInterruptedWholeCommitDiffStops() {
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> intel.graphDiff(D, C, Optional.empty())).isInstanceOf(CancellationException.class);
    }

    @Test
    void annotatedTestsAreLookedUpOncePerReadyCommit() {
        intel.searchPaths(C, s(HOT), 3);
        intel.searchPaths(C, s(HOT), 3);
        intel.searchCallers(C, s(HOT), 3);

        assertThat(counted.calls("methodsAnnotated")).isEqualTo(1);
    }
}
