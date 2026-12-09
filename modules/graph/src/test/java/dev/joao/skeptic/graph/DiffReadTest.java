package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A whole-commit diff reads only call graph kinds, filtered by the facts, and the last diff of a (base, head) pair is
 * kept while neither commit's index changes (FIX-18 F15-3).
 */
class DiffReadTest {
    static final String RUN = "x.S#run()";
    static final String OLD = "x.S#old()";
    static final String NEW = "x.S#fresh()";

    InMemoryCodeFacts memory = new InMemoryCodeFacts();
    CountingCodeFacts counted = new CountingCodeFacts(memory);
    GraphCodeIntel intel = new GraphCodeIntel(counted);

    @BeforeEach
    void commits() {
        memory.at(D).method(RUN, "S.java", 1, 9).method(OLD, "S.java", 10, 12).call(RUN, OLD, "S.java", 2);
        memory.at(C)
                .method(RUN, "S.java", 1, 9)
                .method(NEW, "S.java", 10, 12)
                .call(RUN, NEW, "S.java", 2)
                .reference(Facts.ref(RUN, "x.Type", ReferenceKind.TYPE_USE, "S.java", 3));
    }

    @Test
    void aWholeCommitDiffAsksTheFactsForCallGraphKindsOnly() {
        GraphDiff diff = intel.graphDiff(D, C, Optional.empty());

        assertThat(diff.added()).containsExactly(new Edge(s(RUN), s(NEW), ReferenceKind.CALL));
        assertThat(diff.removed()).containsExactly(new Edge(s(RUN), s(OLD), ReferenceKind.CALL));
        assertThat(counted.calls("references")).as("unfiltered reads").isZero();
        assertThat(counted.calls("referencesOfKinds")).isEqualTo(2);
    }

    @Test
    void theLastWholeCommitDiffOfAPairIsKept() {
        GraphDiff first = intel.graphDiff(D, C, Optional.empty());
        GraphDiff second = intel.graphDiff(D, C, Optional.empty());

        assertThat(second).isEqualTo(first);
        assertThat(counted.calls("referencesOfKinds"))
                .as("reads of both commits, once")
                .isEqualTo(2);
    }

    @Test
    void aKeptDiffIsReadAgainOnceEitherCommitIsReindexed() {
        intel.graphDiff(D, C, Optional.empty());
        memory.at(C).call(RUN, OLD, "S.java", 4);

        GraphDiff after = intel.graphDiff(D, C, Optional.empty());

        assertThat(after.removed()).isEmpty();
        assertThat(counted.calls("referencesOfKinds")).isEqualTo(4);

        memory.at(D).call(RUN, NEW, "S.java", 5);
        assertThat(intel.graphDiff(D, C, Optional.empty()).added()).isEmpty();
        assertThat(counted.calls("referencesOfKinds")).isEqualTo(6);
    }

    @Test
    void theReversedPairIsADifferentDiff() {
        intel.graphDiff(D, C, Optional.empty());

        GraphDiff reversed = intel.graphDiff(C, D, Optional.empty());

        assertThat(reversed.added()).containsExactly(new Edge(s(RUN), s(OLD), ReferenceKind.CALL));
        assertThat(counted.calls("referencesOfKinds")).isEqualTo(4);
    }

    @Test
    void aDiffOfACommitThatIsNotReadyIsNeverKept() {
        InMemoryCodeFacts later = new InMemoryCodeFacts();
        later.at(D).method(RUN, "S.java", 1, 9);
        GraphCodeIntel laterIntel = new GraphCodeIntel(later);
        assertThat(laterIntel.graphDiff(D, C, Optional.empty()).notReady()).containsExactly(C);

        later.at(C).method(RUN, "S.java", 1, 9).method(NEW, "S.java", 10, 12).call(RUN, NEW, "S.java", 2);

        GraphDiff ready = laterIntel.graphDiff(D, C, Optional.empty());
        assertThat(ready.notReady()).isEmpty();
        assertThat(ready.added()).containsExactly(new Edge(s(RUN), s(NEW), ReferenceKind.CALL));
    }
}
