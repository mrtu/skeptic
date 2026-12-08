package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The graph diff counts lambda and anonymous-class edges from the nearest named method, reads only the symbol's
 * own edges when it has one, caps its result and says when a commit is not ready (FIX-15 G-4, G-5, G-9).
 */
class DiffStabilityTest {
    static final CommitSha BASE = Facts.C;
    static final CommitSha HEAD = Facts.D;
    static final String M = "x.M#m()";
    static final String H = "x.H#h()";
    static final String N = "x.N#n()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    CountingCodeFacts counted = new CountingCodeFacts(facts);
    GraphCodeIntel intel = new GraphCodeIntel(counted);

    /** At base, {@code m} holds one lambda calling {@code h}. At head, a new lambda calling {@code n} comes first. */
    private void lambdaInserted() {
        facts.at(BASE)
                .type("x.M", "M.java", 1, 20)
                .method(M, "M.java", 2, 10)
                .symbol(SymbolKind.LAMBDA, M + "$lambda1", "M.java", 4, 4)
                .reference(ref(M, M + "$lambda1", ReferenceKind.CONTAINS_LAMBDA, "M.java", 4))
                .call(M + "$lambda1", H, "M.java", 4);
        facts.at(HEAD)
                .type("x.M", "M.java", 1, 20)
                .method(M, "M.java", 2, 10)
                .symbol(SymbolKind.LAMBDA, M + "$lambda1", "M.java", 3, 3)
                .symbol(SymbolKind.LAMBDA, M + "$lambda2", "M.java", 5, 5)
                .reference(ref(M, M + "$lambda1", ReferenceKind.CONTAINS_LAMBDA, "M.java", 3))
                .reference(ref(M, M + "$lambda2", ReferenceKind.CONTAINS_LAMBDA, "M.java", 5))
                .call(M + "$lambda1", N, "M.java", 3)
                .call(M + "$lambda2", H, "M.java", 5);
    }

    @Test
    void insertingALambdaAddsOnlyItsOwnEdges() {
        lambdaInserted();
        GraphDiff diff = intel.graphDiff(BASE, HEAD, Optional.empty());
        assertThat(diff.added())
                .containsExactlyInAnyOrder(
                        new Edge(s(M), s(N), ReferenceKind.CALL),
                        new Edge(s(M), s(M + "$lambda2"), ReferenceKind.CONTAINS_LAMBDA));
        assertThat(diff.removed()).isEmpty();
        assertThat(diff.complete()).isTrue();
    }

    @Test
    void insertingAnAnonymousClassAddsOnlyItsOwnEdges() {
        String o1 = "x.O$1";
        String o2 = "x.O$2";
        String make = "x.O#make()";
        facts.at(BASE)
                .type("x.O", "O.java", 1, 30)
                .method(make, "O.java", 2, 20)
                .symbol(SymbolKind.ANONYMOUS_CLASS, o1, "O.java", 4, 8)
                .method(o1 + "#run()", "O.java", 5, 7)
                .reference(ref(make, o1, ReferenceKind.CONTAINS_CLASS, "O.java", 4))
                .call(o1 + "#run()", H, "O.java", 6);
        facts.at(HEAD)
                .type("x.O", "O.java", 1, 30)
                .method(make, "O.java", 2, 20)
                .symbol(SymbolKind.ANONYMOUS_CLASS, o1, "O.java", 3, 5)
                .method(o1 + "#run()", "O.java", 4, 4)
                .symbol(SymbolKind.ANONYMOUS_CLASS, o2, "O.java", 6, 10)
                .method(o2 + "#run()", "O.java", 7, 9)
                .symbol(SymbolKind.LAMBDA, o2 + "#run()$lambda1", "O.java", 8, 8)
                .reference(ref(make, o1, ReferenceKind.CONTAINS_CLASS, "O.java", 3))
                .reference(ref(make, o2, ReferenceKind.CONTAINS_CLASS, "O.java", 6))
                .call(o1 + "#run()", N, "O.java", 4)
                .reference(ref(o2 + "#run()", o2 + "#run()$lambda1", ReferenceKind.CONTAINS_LAMBDA, "O.java", 8))
                .call(o2 + "#run()$lambda1", H, "O.java", 8);

        GraphDiff diff = intel.graphDiff(BASE, HEAD, Optional.empty());

        assertThat(diff.added())
                .containsExactlyInAnyOrder(
                        new Edge(s(make), s(N), ReferenceKind.CALL),
                        new Edge(s(make), s(o2), ReferenceKind.CONTAINS_CLASS),
                        new Edge(s(make), s(o2 + "#run()$lambda1"), ReferenceKind.CONTAINS_LAMBDA));
        assertThat(diff.removed()).isEmpty();
    }

    @Test
    void aSymbolDiffReadsOnlyThatSymbolsEdgesAndItsLambdas() {
        lambdaInserted();
        facts.at(BASE).method("x.Q#q()", "Q.java", 1, 3).call("x.Q#q()", M, "Q.java", 2);
        facts.at(HEAD).method("x.Q#q()", "Q.java", 1, 3);

        GraphDiff diff = intel.graphDiff(BASE, HEAD, Optional.of(s(M)));

        assertThat(diff.added())
                .containsExactlyInAnyOrder(
                        new Edge(s(M), s(N), ReferenceKind.CALL),
                        new Edge(s(M), s(M + "$lambda2"), ReferenceKind.CONTAINS_LAMBDA));
        assertThat(diff.removed()).containsExactly(new Edge(s("x.Q#q()"), s(M), ReferenceKind.CALL));
        assertThat(counted.calls("references")).as("no whole-commit scan").isZero();
        assertThat(intel.graphDiff(BASE, HEAD, Optional.of(s(H))))
                .as("h is called at both commits, from the same method")
                .isEqualTo(new GraphDiff(Set.of(), Set.of()));
    }

    @Test
    void aDiffOverItsLimitIsCutAndSaysSo() {
        facts.at(BASE).method(M, "M.java", 1, 9);
        facts.at(HEAD).method(M, "M.java", 1, 9);
        for (int i = 0; i < 5; i++) {
            facts.at(HEAD).call(M, "x.T" + i + "#t()", "M.java", 2 + i);
        }
        GraphCodeIntel capped = new GraphCodeIntel(facts, new GraphLimits(16, 3, 100));

        GraphDiff whole = capped.graphDiff(BASE, HEAD, Optional.empty());
        GraphDiff one = capped.graphDiff(BASE, HEAD, Optional.of(s(M)));

        for (GraphDiff diff : new GraphDiff[] {whole, one}) {
            assertThat(diff.added()).hasSize(3);
            assertThat(diff.truncated()).isTrue();
            assertThat(diff.complete()).isFalse();
        }
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 5, 100))
                        .graphDiff(BASE, HEAD, Optional.empty())
                        .truncated())
                .isFalse();
    }

    @Test
    void aCommitThatIsNotReadyIsNamedRatherThanReadAsNoChange() {
        lambdaInserted();
        CommitSha missing = CommitSha.of("f".repeat(40));
        GraphDiff diff = intel.graphDiff(BASE, missing, Optional.empty());
        assertThat(diff.added()).isEmpty();
        assertThat(diff.removed()).isEmpty();
        assertThat(diff.notReady()).containsExactly(missing);
        assertThat(diff.complete()).isFalse();
        assertThat(intel.graphDiff(missing, missing, Optional.of(s(M))).notReady())
                .containsExactly(missing);
    }
}
