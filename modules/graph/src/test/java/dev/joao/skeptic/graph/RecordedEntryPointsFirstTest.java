package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Wave M3b review, N20-3: tests found by annotation joined the recorded entry points as equals, and paths were cut
 * shortest first, so a symbol reached by more tests than the limit lost its one {@code main} path.
 */
class RecordedEntryPointsFirstTest {
    private static final String RUN = "x.Service#run()";
    private static final String MAIN = "x.App#main(java.lang.String[])";
    private static final String MID = "x.App#start()";

    @Test
    void aCutListKeepsTheRecordedEntryPointsAheadOfTestsFoundByAnnotation() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        InMemoryCodeFacts.CommitFacts at = facts.at(C)
                .type("x.Service", "Service.java", 1, 20)
                .method(RUN, "Service.java", 2, 8)
                .type("x.App", "App.java", 1, 20)
                .method(MAIN, "App.java", 2, 6)
                .method(MID, "App.java", 8, 12)
                .call(MAIN, MID, "App.java", 4)
                .call(MID, RUN, "App.java", 10)
                .entryPoint(MAIN, EntryPointKind.MAIN, "Main App")
                .type("x.ServiceTest", "ServiceTest.java", 1, 100);
        for (int i = 1; i <= 5; i++) {
            String test = "x.ServiceTest#t" + i + "()";
            at.symbol(test(test, 10 * i)).call(test, RUN, "ServiceTest.java", 10 * i + 2);
        }

        PathResult found = new GraphCodeIntel(facts, new GraphLimits(16, 3, 1_000)).searchPaths(C, s(RUN), 8);

        assertThat(found.truncated()).isTrue();
        assertThat(found.testsFromAnnotations()).isTrue();
        assertThat(found.paths()).hasSize(3);
        assertThat(found.paths()).extracting(p -> p.entryPoint().kind()).containsOnlyOnce(EntryPointKind.MAIN);
        assertThat(found.paths())
                .as("still shortest first")
                .extracting(p -> p.steps().size())
                .isSorted();
    }

    @Test
    void anUncutListIsShortestFirstAsBefore() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        facts.at(C)
                .type("x.Service", "Service.java", 1, 20)
                .method(RUN, "Service.java", 2, 8)
                .type("x.App", "App.java", 1, 20)
                .method(MAIN, "App.java", 2, 6)
                .method(MID, "App.java", 8, 12)
                .call(MAIN, MID, "App.java", 4)
                .call(MID, RUN, "App.java", 10)
                .entryPoint(MAIN, EntryPointKind.MAIN, "Main App")
                .type("x.ServiceTest", "ServiceTest.java", 1, 100)
                .symbol(test("x.ServiceTest#t1()", 10))
                .call("x.ServiceTest#t1()", RUN, "ServiceTest.java", 12);

        PathResult found = new GraphCodeIntel(facts, new GraphLimits(16, 10, 1_000)).searchPaths(C, s(RUN), 8);

        assertThat(found.truncated()).isFalse();
        assertThat(found.paths())
                .extracting(p -> p.entryPoint().kind())
                .containsExactly(EntryPointKind.TEST, EntryPointKind.MAIN);
    }

    private static SymbolFact test(String id, int line) {
        String name = id.substring(id.indexOf('#') + 1, id.indexOf('('));
        return new SymbolFact(
                s(id),
                SymbolKind.METHOD,
                name,
                "void " + name + "()",
                Optional.empty(),
                new SourceLocation(RepoPath.of("ServiceTest.java"), LineRange.of(line, line + 4)),
                new NamePosition(line, 10, 10 + name.length()),
                Optional.of(s("x.ServiceTest")),
                Set.of("public"),
                List.of("org.junit.jupiter.api.Test"));
    }
}
