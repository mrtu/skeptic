package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import org.junit.jupiter.api.Test;

/**
 * The limits bound the work, not only the output, and a cut answer says so (FIX-15 G-2, G-3, G-7). DESIGN §9.4: an
 * incomplete list must never read as the whole answer.
 */
class WorkBoundsTest {
    static final String T = "x.T#t()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    CountingCodeFacts counted = new CountingCodeFacts(facts);

    /** {@code n} direct callers of {@link #T}, {@code x.C0#c()} to {@code x.C<n-1>#c()}, one file each. */
    private void callers(int n) {
        at.method(T, "T.java", 1, 3);
        for (int i = 0; i < n; i++) {
            String caller = "x.C" + i + "#c()";
            at.method(caller, "C" + i + ".java", 1, 3).call(caller, T, "C" + i + ".java", 2);
        }
    }

    @Test
    void aCallerCapBoundsTheCallsMadeToTheFacts() {
        callers(2_000);
        GraphCodeIntel intel = new GraphCodeIntel(counted, new GraphLimits(16, 2, 5));

        CallerResult result = intel.searchCallers(C, s(T), 5);

        assertThat(result.sites()).hasSize(2);
        assertThat(result.truncated()).isTrue();
        assertThat(counted.calls()).as("calls to CodeFacts").isLessThan(30);
    }

    @Test
    void aNodeCapBoundsThePathSearch() {
        callers(2_000);
        at.entryPoint("x.C1999#c()", EntryPointKind.MAIN, "Main C1999");
        GraphCodeIntel intel = new GraphCodeIntel(counted, new GraphLimits(16, 1_000, 5));

        PathResult result = intel.searchPaths(C, s(T), 5);

        assertThat(result.truncated()).isTrue();
        assertThat(counted.calls()).as("calls to CodeFacts").isLessThan(30);
    }

    @Test
    void callersAreTruncatedOnlyWhenMoreExist() {
        callers(15);
        GraphCodeIntel intel = new GraphCodeIntel(facts, new GraphLimits(16, 10, 100));
        CallerResult cut = intel.searchCallers(C, s(T), 3);
        assertThat(cut.sites()).hasSize(10).extracting(CallSite::depth).containsOnly(1);
        assertThat(cut.truncated()).isTrue();

        CallerResult exact = new GraphCodeIntel(facts, new GraphLimits(16, 15, 100)).searchCallers(C, s(T), 3);
        assertThat(exact.sites()).hasSize(15);
        assertThat(exact.truncated()).isFalse();
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 15, 100)).callers(C, s(T), 3))
                .isEqualTo(exact.sites());
    }

    @Test
    void aSecondLevelThatOverflowsIsTruncated() {
        callers(3);
        at.method("x.Top#t()", "Top.java", 1, 3)
                .call("x.Top#t()", "x.C0#c()", "Top.java", 2)
                .method("x.Top2#t()", "Top2.java", 1, 3)
                .call("x.Top2#t()", "x.C1#c()", "Top2.java", 2);
        CallerResult result = new GraphCodeIntel(facts, new GraphLimits(16, 4, 100)).searchCallers(C, s(T), 3);
        assertThat(result.sites())
                .extracting(CallSite::caller)
                .containsExactly(s("x.C0#c()"), s("x.C1#c()"), s("x.C2#c()"), s("x.Top#t()"));
        assertThat(result.truncated()).isTrue();
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 5, 100))
                        .searchCallers(C, s(T), 3)
                        .truncated())
                .isFalse();
    }

    @Test
    void aPathSearchThatEndsWithinItsLimitsIsComplete() {
        callers(3);
        at.entryPoint("x.C2#c()", EntryPointKind.MAIN, "Main C2");
        PathResult result = new GraphCodeIntel(facts).searchPaths(C, s(T), 5);
        assertThat(result.truncated()).isFalse();
        assertThat(result.paths()).extracting(p -> p.entryPoint().symbol()).containsExactly(s("x.C2#c()"));
    }

    @Test
    void pathsCutAtTheResultLimitAreTruncated() {
        callers(3);
        at.entryPoint("x.C0#c()", EntryPointKind.MAIN, "Main C0")
                .entryPoint("x.C1#c()", EntryPointKind.MAIN, "Main C1");
        PathResult result = new GraphCodeIntel(facts, new GraphLimits(16, 1, 100)).searchPaths(C, s(T), 5);
        assertThat(result.paths()).hasSize(1);
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void aClampedDepthWithCallersLeftIsTruncated() {
        at.method(T, "T.java", 1, 3);
        String below = T;
        for (int i = 0; i < 4; i++) {
            String caller = "x.L" + i + "#a()";
            at.method(caller, "L" + i + ".java", 1, 3).call(caller, below, "L" + i + ".java", 2);
            below = caller;
        }
        GraphCodeIntel intel = new GraphCodeIntel(facts, new GraphLimits(2, 100, 100));
        assertThat(intel.searchCallers(C, s(T), 2).truncated())
                .as("the depth asked for")
                .isFalse();
        assertThat(intel.searchCallers(C, s(T), 3).sites()).hasSize(2);
        assertThat(intel.searchCallers(C, s(T), 3).truncated())
                .as("clamped from 3 to 2")
                .isTrue();
        assertThat(intel.searchPaths(C, s(T), 3).truncated()).isTrue();
        assertThat(new GraphCodeIntel(facts, new GraphLimits(4, 100, 100))
                        .searchCallers(C, s(T), 9)
                        .truncated())
                .as("clamped, but nothing left above")
                .isFalse();
    }

    @Test
    void aChangedStatusReloadsTheEntryPoints() {
        callers(3);
        GraphCodeIntel intel = new GraphCodeIntel(counted);
        assertThat(intel.callers(C, s(T), 2)).hasSize(3);
        // A re-index adds a file and an entry point: the status changes, so the cache is not used
        at.method("x.Top#t()", "Top.java", 1, 3)
                .call("x.Top#t()", "x.C0#c()", "Top.java", 2)
                .entryPoint("x.C0#c()", EntryPointKind.MAIN, "Main C0");
        assertThat(intel.callers(C, s(T), 2)).extracting(CallSite::caller).doesNotContain(s("x.Top#t()"));
        assertThat(counted.calls("entryPoints")).isEqualTo(2);
    }

    @Test
    void entryPointsAreReadOncePerReadyCommit() {
        callers(3);
        at.entryPoint("x.C2#c()", EntryPointKind.MAIN, "Main C2");
        GraphCodeIntel intel = new GraphCodeIntel(counted);

        intel.callers(C, s(T), 2);
        intel.callers(C, s("x.C0#c()"), 2);
        intel.pathsToEntryPoints(C, s(T), 2);

        assertThat(counted.calls("entryPoints")).isEqualTo(1);
        // A commit that is not indexed is never cached, so indexing it later is seen
        intel.callers(Facts.D, s(T), 2);
        intel.callers(Facts.D, s(T), 2);
        assertThat(counted.calls("entryPoints")).isEqualTo(1);
    }
}
