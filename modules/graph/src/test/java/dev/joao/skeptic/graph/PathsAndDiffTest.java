package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Paths to entry points and graph diff, beyond what the contract covers. */
class PathsAndDiffTest {
    static final String T = "x.T#t()";
    static final String NEAR = "x.Near#a()";
    static final String MID = "x.Mid#a()";
    static final String FAR = "x.Far#a()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    /** {@code FAR ─► MID ─► T} and {@code NEAR ─► T}, with FAR and NEAR as entry points. */
    private InMemoryCodeFacts.CommitFacts paths() {
        return facts.at(C)
                .method(T, "T.java", 1, 3)
                .method(NEAR, "Near.java", 1, 3)
                .method(MID, "Mid.java", 1, 3)
                .method(FAR, "Far.java", 1, 3)
                .call(NEAR, T, "Near.java", 2)
                .call(MID, T, "Mid.java", 2)
                .call(FAR, MID, "Far.java", 2)
                .entryPoint(FAR, EntryPointKind.REST, "POST /far")
                .entryPoint(NEAR, EntryPointKind.REST, "POST /near");
    }

    @Test
    void shorterPathsFirst() {
        paths();
        assertThat(intel.pathsToEntryPoints(C, s(T), 5))
                .extracting(p -> p.entryPoint().displayName(), p -> p.steps().size())
                .containsExactly(tuple("POST /near", 1), tuple("POST /far", 2));
    }

    @Test
    void aSymbolThatIsAnEntryPointHasAPathWithNoSteps() {
        paths().entryPoint(T, EntryPointKind.TEST, "Test T");
        assertThat(intel.pathsToEntryPoints(C, s(T), 0))
                .extracting(p -> p.entryPoint().displayName(), p -> p.steps().size())
                .containsExactly(tuple("Test T", 0));
        assertThat(intel.pathsToEntryPoints(C, s(T), -1)).isEmpty();
    }

    @Test
    void everyEntryPointOnASymbolGetsAPath() {
        paths().entryPoint(FAR, EntryPointKind.REST, "GET /far");
        assertThat(intel.pathsToEntryPoints(C, s(T), 5))
                .extracting(p -> p.entryPoint().displayName())
                .containsExactly("POST /near", "GET /far", "POST /far");
    }

    @Test
    void pathsAreCappedByResultsAndTheSearchByNodes() {
        paths();
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 1, 100)).pathsToEntryPoints(C, s(T), 5))
                .extracting(p -> p.entryPoint().displayName())
                .containsExactly("POST /near");
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 100, 2)).pathsToEntryPoints(C, s(T), 5))
                .extracting(p -> p.entryPoint().displayName())
                .containsExactly("POST /near");
    }

    @Test
    void pathStepsRunFromTheEntryPointDown() {
        paths();
        EntryPath far = intel.pathsToEntryPoints(C, s(T), 5).getLast();
        assertThat(far.steps())
                .extracting(CallSite::caller, CallSite::callee, CallSite::depth)
                .containsExactly(tuple(s(FAR), s(MID), 2), tuple(s(MID), s(T), 1));
    }

    private static final CommitSha BASE = C;
    private static final CommitSha HEAD = D;

    private void diffGraph() {
        facts.at(BASE)
                .call("x.A#a()", "x.B#b()", "A.java", 3)
                .call("x.A#a()", "x.C#c()", "A.java", 4)
                .reference(ref("x.A#a()", "x.T", ReferenceKind.TYPE_USE, "A.java", 5))
                .call("x.Q#q()", "x.B#b()", "Q.java", 3);
        facts.at(HEAD)
                .call("x.A#a()", "x.B#b()", "A.java", 9)
                .reference(ref("x.A#a()", "x.A#a()$lambda1", ReferenceKind.CONTAINS_LAMBDA, "A.java", 4))
                .reference(ref("x.A#a()", "x.U", ReferenceKind.TYPE_USE, "A.java", 5))
                .call("x.Q#q()", "x.B#b()", "Q.java", 3)
                .reference(ref("x.Q#q()", "x.A#a()", ReferenceKind.METHOD_REF, "Q.java", 4));
    }

    @Test
    void diffComparesEdgesWithoutPositionsOrTypeUses() {
        diffGraph();
        GraphDiff diff = intel.graphDiff(BASE, HEAD, Optional.empty());
        assertThat(diff.added())
                .containsExactlyInAnyOrder(
                        new Edge(s("x.A#a()"), s("x.A#a()$lambda1"), ReferenceKind.CONTAINS_LAMBDA),
                        new Edge(s("x.Q#q()"), s("x.A#a()"), ReferenceKind.METHOD_REF));
        assertThat(diff.removed()).containsExactly(new Edge(s("x.A#a()"), s("x.C#c()"), ReferenceKind.CALL));
    }

    @Test
    void diffForOneSymbolKeepsEdgesFromOrToIt() {
        diffGraph();
        assertThat(intel.graphDiff(BASE, HEAD, Optional.of(s("x.C#c()"))))
                .isEqualTo(new GraphDiff(Set.of(), Set.of(new Edge(s("x.A#a()"), s("x.C#c()"), ReferenceKind.CALL))));
        assertThat(intel.graphDiff(BASE, HEAD, Optional.of(s("x.Q#q()"))))
                .isEqualTo(new GraphDiff(
                        Set.of(new Edge(s("x.Q#q()"), s("x.A#a()"), ReferenceKind.METHOD_REF)), Set.of()));
        assertThat(intel.graphDiff(BASE, HEAD, Optional.of(s("x.B#b()")))).isEqualTo(new GraphDiff(Set.of(), Set.of()));
    }

    @Test
    void diffAgainstACommitThatIsNotIndexedIsEmpty() {
        facts.at(BASE).call("x.A#a()", "x.B#b()", "A.java", 3);
        CommitSha missing = CommitSha.of("f".repeat(40));
        assertThat(intel.graphDiff(BASE, missing, Optional.empty()))
                .isEqualTo(new GraphDiff(Set.of(), Set.of(), false, Set.of(missing)));
        assertThat(intel.graphDiff(missing, BASE, Optional.empty()))
                .isEqualTo(new GraphDiff(Set.of(), Set.of(), false, Set.of(missing)));
    }
}
