package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Each query reads one snapshot of the facts (FIX-18 F15-1): every read goes through the facts its one
 * {@code snapshot} call hands it, so a re-index or prune that lands mid-query can't make it read part of a commit.
 */
class SnapshotTest {
    static final String RUN = "x.S#run()";
    static final String HELPER = "x.S#helper()";
    static final String MAIN = "x.M#main()";

    static Stream<Arguments> queries() {
        return Stream.of(
                query("definition", i -> i.definition(C, RepoPath.of("S.java"), 4, 1)),
                query("hover", i -> i.hover(C, RepoPath.of("S.java"), 4, 1)),
                query("references", i -> i.searchReferences(C, s(HELPER))),
                query("callers", i -> i.searchCallers(C, s(HELPER), 3)),
                query("callees", i -> i.searchCallees(C, s(RUN))),
                query("overrides", i -> i.searchOverrides(C, s(RUN))),
                query("paths", i -> i.searchPaths(C, s(HELPER), 3)),
                query("whole diff", i -> i.graphDiff(D, C, Optional.empty())),
                query("symbol diff", i -> i.graphDiff(D, C, Optional.of(s(RUN)))));
    }

    private static Arguments query(String name, Consumer<CodeIntel> query) {
        return Arguments.of(name, query);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("queries")
    void aQueryReadsOnlyThroughItsOneSnapshot(String name, Consumer<CodeIntel> query) {
        InMemoryCodeFacts memory = new InMemoryCodeFacts();
        memory.at(D).method(RUN, "S.java", 1, 3);
        memory.at(C)
                .method(RUN, "S.java", 1, 5)
                .method(HELPER, "S.java", 6, 8)
                .method(MAIN, "M.java", 1, 3)
                .method("x.Sub#run()", "Sub.java", 1, 3)
                .override("x.Sub#run()", RUN)
                .call(RUN, HELPER, "S.java", 4)
                .call(MAIN, RUN, "M.java", 2)
                .entryPoint(MAIN, EntryPointKind.MAIN, "Main");
        CountingCodeFacts inside = new CountingCodeFacts(memory);
        CountingCodeFacts outside = new CountingCodeFacts(memory, inside);

        query.accept(new GraphCodeIntel(outside));

        assertThat(outside.calls("snapshot")).as("snapshots taken").isEqualTo(1);
        assertThat(outside.reads()).as("reads outside the snapshot").isZero();
        assertThat(inside.reads()).as("reads through the snapshot").isPositive();
    }
}
