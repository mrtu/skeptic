package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Depth limits, result limits, cycles and the choice of one call site per caller. */
class SearchBoundsTest {
    static final String T = "x.T#t()";
    static final String L1 = "x.L1#a()";
    static final String L2 = "x.L2#a()";
    static final String L3 = "x.L3#a()";
    static final String L4 = "x.L4#a()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);

    /** A chain {@code L4 ─► L3 ─► L2 ─► L1 ─► T}. */
    @BeforeEach
    void chain() {
        at.method(T, "T.java", 1, 3)
                .method(L1, "L1.java", 1, 3)
                .method(L2, "L2.java", 1, 3)
                .method(L3, "L3.java", 1, 3)
                .method(L4, "L4.java", 1, 3)
                .call(L1, T, "L1.java", 2)
                .call(L2, L1, "L2.java", 2)
                .call(L3, L2, "L3.java", 2)
                .call(L4, L3, "L4.java", 2);
    }

    private GraphCodeIntel intel() {
        return new GraphCodeIntel(facts);
    }

    @Test
    void depthBoundsTheSearch() {
        assertThat(intel().callers(C, s(T), 2))
                .extracting(CallSite::caller, CallSite::callee, CallSite::depth)
                .containsExactly(tuple(s(L1), s(T), 1), tuple(s(L2), s(L1), 2));
        assertThat(intel().callers(C, s(T), 4)).hasSize(4);
        assertThat(intel().callers(C, s(T), 40)).hasSize(4);
    }

    @Test
    void depthBelowOneHasNoCallers() {
        assertThat(intel().callers(C, s(T), 0)).isEmpty();
        assertThat(intel().callers(C, s(T), -1)).isEmpty();
    }

    @Test
    void depthIsClampedToTheLimit() {
        GraphCodeIntel intel = new GraphCodeIntel(facts, new GraphLimits(3, 100, 100));
        assertThat(intel.callers(C, s(T), 10)).extracting(CallSite::caller).containsExactly(s(L1), s(L2), s(L3));
        at.entryPoint(L4, EntryPointKind.MAIN, "Main L4");
        assertThat(intel.pathsToEntryPoints(C, s(T), 10)).isEmpty();
        assertThat(intel().pathsToEntryPoints(C, s(T), 10))
                .extracting(p -> p.entryPoint().symbol())
                .containsExactly(s(L4));
    }

    @Test
    void resultsAreCappedInBreadthFirstOrder() {
        at.method("x.M#a()", "M.java", 1, 3).call("x.M#a()", T, "M.java", 2);
        GraphCodeIntel intel = new GraphCodeIntel(facts, new GraphLimits(16, 2, 100));
        assertThat(intel.callers(C, s(T), 5))
                .extracting(CallSite::caller, CallSite::depth)
                .containsExactly(tuple(s(L1), 1), tuple(s("x.M#a()"), 1));
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 3, 100)).callers(C, s(T), 5))
                .extracting(CallSite::caller)
                .containsExactly(s(L1), s("x.M#a()"), s(L2));
    }

    @Test
    void cyclesEnd() {
        at.call(T, L4, "T.java", 2);
        assertThat(intel().callers(C, s(T), 50))
                .extracting(CallSite::caller, CallSite::depth)
                .containsExactly(tuple(s(L1), 1), tuple(s(L2), 2), tuple(s(L3), 3), tuple(s(L4), 4), tuple(s(T), 5));
    }

    @Test
    void aRecursiveMethodIsItsOwnCallerOnce() {
        at.call(T, T, "T.java", 2);
        assertThat(intel().callers(C, s(T), 50))
                .extracting(CallSite::caller, CallSite::depth)
                .containsExactly(tuple(s(L1), 1), tuple(s(T), 1), tuple(s(L2), 2), tuple(s(L3), 3), tuple(s(L4), 4));
    }

    @Test
    void eachCallerAppearsOnceAtItsSmallestDepth() {
        // L3 calls T directly as well as through L2 and L1
        at.call(L3, T, "L3.java", 3);
        assertThat(intel().callers(C, s(T), 5))
                .extracting(CallSite::caller, CallSite::callee, CallSite::depth)
                .containsExactly(
                        tuple(s(L1), s(T), 1), tuple(s(L3), s(T), 1), tuple(s(L2), s(L1), 2), tuple(s(L4), s(L3), 2));
    }

    @Test
    void theFirstCallSiteOfACallerIsKept() {
        at.call(L1, T, "L1.java", 1);
        assertThat(intel().callers(C, s(T), 1))
                .extracting(CallSite::caller, CallSite::line)
                .containsExactly(tuple(s(L1), 1));
    }

    @Test
    void callersAreOrderedByPathThenLineWithinADepth() {
        at.method("x.A#a()", "A.java", 1, 9)
                .method("x.B#b()", "A.java", 10, 19)
                .call("x.B#b()", T, "A.java", 3)
                .call("x.A#a()", T, "A.java", 12)
                .method("x.Z#z()", "Z.java", 1, 9)
                .call("x.Z#z()", T, "Z.java", 1);
        assertThat(intel().callers(C, s(T), 1))
                .extracting(CallSite::caller)
                .containsExactly(s("x.B#b()"), s("x.A#a()"), s(L1), s("x.Z#z()"));
    }

    @Test
    void entryPointsEndTheSearch() {
        at.entryPoint(L2, EntryPointKind.REST, "POST /l2");
        assertThat(intel().callers(C, s(T), 10)).extracting(CallSite::caller).containsExactly(s(L1), s(L2));
    }

    @Test
    void aTargetThatIsAnEntryPointIsStillSearched() {
        at.entryPoint(T, EntryPointKind.REST, "POST /t");
        assertThat(intel().callers(C, s(T), 1)).extracting(CallSite::caller).containsExactly(s(L1));
    }

    @Test
    void unknownSymbolsAndCommitsHaveNoCallers() {
        assertThat(intel().callers(C, s("x.Nope#n()"), 3)).isEmpty();
        assertThat(intel().callers(D, s(T), 3)).isEmpty();
        assertThat(intel().callees(D, s(L1))).isEmpty();
        assertThat(intel().pathsToEntryPoints(D, s(T), 3)).isEmpty();
    }

    @Test
    void limitsMustBePositive() {
        assertThatThrownBy(() -> new GraphLimits(0, 1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GraphLimits(1, 0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GraphLimits(1, 1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GraphLimits(1, 1, 1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new GraphLimits(1, 1, 1).maxNodes()).isEqualTo(1);
        assertThat(new GraphLimits(1, 1, 1).maxEdges()).isEqualTo(2_000_000);
        assertThat(GraphLimits.DEFAULT).isEqualTo(new GraphLimits(16, 1_000, 100_000));
    }
}
