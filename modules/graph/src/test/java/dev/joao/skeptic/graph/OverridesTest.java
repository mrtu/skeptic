package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Overrides in both directions over {@code lib.L#m ◄─ I#m ◄─ A#m ◄─ C1#m, C2#m}, where {@code lib.L} is not
 * indexed.
 */
class OverridesTest {
    static final String LIB = "lib.L#m()";
    static final String I = "x.I#m()";
    static final String A = "x.A#m()";
    static final String C1 = "x.C1#m()";
    static final String C2 = "x.C2#m()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    @BeforeEach
    void graph() {
        at.method(I, "I.java", 2, 2)
                .method(A, "A.java", 2, 4)
                .method(C2, "C2.java", 2, 4)
                .method(C1, "C1.java", 2, 4)
                .override(I, LIB)
                .override(A, I)
                .override(C2, A)
                .override(C1, A);
    }

    @Test
    void upwardsNearestFirstAndOnlyIndexed() {
        assertThat(intel.overrides(C, s(C1))).extracting(SymbolFact::id).containsExactly(s(A), s(I));
    }

    @Test
    void downwardsTransitivelyNearestFirst() {
        assertThat(intel.overrides(C, s(I))).extracting(SymbolFact::id).containsExactly(s(A), s(C1), s(C2));
    }

    @Test
    void bothWaysFromTheMiddle() {
        assertThat(intel.overrides(C, s(A))).extracting(SymbolFact::id).containsExactly(s(I), s(C1), s(C2));
    }

    @Test
    void cappedAtTheResultLimit() {
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 2, 10)).overrides(C, s(A)))
                .extracting(SymbolFact::id)
                .containsExactly(s(I), s(C1));
    }

    @Test
    void cyclesInBadDataEndWithoutListingTheSymbolOrRepeats() {
        at.method("x.P#m()", "P.java", 1, 1)
                .method("x.Q#m()", "Q.java", 1, 1)
                .override("x.P#m()", "x.Q#m()")
                .override("x.Q#m()", "x.P#m()");
        assertThat(intel.overrides(C, s("x.P#m()"))).extracting(SymbolFact::id).containsExactly(s("x.Q#m()"));
    }

    @Test
    void nothingForUnknownSymbolsOrCommits() {
        assertThat(intel.overrides(C, s("x.Nope#m()"))).isEmpty();
        assertThat(intel.overrides(D, s(A))).isEmpty();
    }
}
