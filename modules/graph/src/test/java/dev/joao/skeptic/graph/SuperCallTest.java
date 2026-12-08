package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code super.m()} is bound statically, so it is never expanded to overrides (FIX-15 G-1).
 *
 * <pre>
 * Base#m ◄─ A#m, B#m        A#m ─super─► Base#m, B#m ─super─► Base#m
 * E#e (main) ─► B#m          U#u ─► Base#m
 * </pre>
 */
class SuperCallTest {
    static final String BASE = "x.Base#m()";
    static final String A = "x.A#m()";
    static final String B = "x.B#m()";
    static final String E = "x.E#e()";
    static final String U = "x.U#u()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    @BeforeEach
    void graph() {
        at.type("x.Base", "Base.java", 1, 5)
                .method(BASE, "Base.java", 2, 4)
                .type("x.A", "A.java", 1, 5)
                .method(A, "A.java", 2, 4)
                .type("x.B", "B.java", 1, 5)
                .method(B, "B.java", 2, 4)
                .override(A, BASE)
                .override(B, BASE)
                .superCall(A, BASE, "A.java", 3)
                .superCall(B, BASE, "B.java", 3)
                .type("x.E", "E.java", 1, 5)
                .method(E, "E.java", 2, 4)
                .call(E, B, "E.java", 3)
                .entryPoint(E, EntryPointKind.MAIN, "Main E")
                .type("x.U", "U.java", 1, 5)
                .method(U, "U.java", 2, 4)
                .call(U, BASE, "U.java", 3);
    }

    @Test
    void aSuperCallIsACallerOfTheMethodItNames() {
        assertThat(intel.callers(C, s(BASE), 1))
                .extracting(CallSite::caller, CallSite::kind, CallSite::confidence, CallSite::via)
                .containsExactly(
                        tuple(s(A), ReferenceKind.SUPER_CALL, Confidence.RESOLVED, Optional.empty()),
                        tuple(s(B), ReferenceKind.SUPER_CALL, Confidence.RESOLVED, Optional.empty()),
                        tuple(s(U), ReferenceKind.CALL, Confidence.RESOLVED, Optional.empty()));
    }

    @Test
    void aSuperCallIsNeverExpandedToTheOverrides() {
        // Only U's virtual call can reach A#m
        assertThat(intel.callers(C, s(A), 1))
                .extracting(CallSite::caller, CallSite::confidence, CallSite::via)
                .containsExactly(tuple(s(U), Confidence.DISPATCH, Optional.of(s(BASE))));
        assertThat(intel.pathsToEntryPoints(C, s(A), 5)).isEmpty();
    }

    @Test
    void aPathThroughASuperCallStaysOnTheMethodNamed() {
        assertThat(intel.pathsToEntryPoints(C, s(BASE), 5))
                .singleElement()
                .satisfies(p -> assertThat(p.steps())
                        .extracting(CallSite::caller, CallSite::callee, CallSite::kind)
                        .containsExactly(
                                tuple(s(E), s(B), ReferenceKind.CALL), tuple(s(B), s(BASE), ReferenceKind.SUPER_CALL)));
    }

    @Test
    void calleesListSuperCalls() {
        assertThat(intel.callees(C, s(A)))
                .extracting(CallSite::callee, CallSite::kind)
                .containsExactly(tuple(s(BASE), ReferenceKind.SUPER_CALL));
    }
}
