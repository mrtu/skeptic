package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Dispatch expansion (DESIGN §9.4) through abstract classes, interfaces, several levels, method references and
 * library interfaces.
 *
 * <pre>
 * abstract Shape#area  ◄─ Circle#area, Square#area
 * Report#total ─► Shape#area (line 4)
 * Report#circle ─► Circle#area (line 12)
 * Report#both ─► Shape#area (line 17), Circle#area (line 20)
 * I#m ◄─ A#m ◄─ C#m           U#viaI ─► I#m, U#viaA ─► A#m
 * java.lang.Runnable#run ◄─ Task#run    Exec#go ─► java.lang.Runnable#run (not indexed)
 * </pre>
 */
class DispatchTest {
    static final String SHAPE = "x.Shape#area()";
    static final String CIRCLE = "x.Circle#area()";
    static final String SQUARE = "x.Square#area()";
    static final String TOTAL = "x.Report#total()";
    static final String CIRCLE_ONLY = "x.Report#circle()";
    static final String BOTH = "x.Report#both()";
    static final String I = "x.I#m()";
    static final String A = "x.A#m()";
    static final String CM = "x.C#m()";
    static final String VIA_I = "x.U#viaI()";
    static final String VIA_A = "x.U#viaA()";
    static final String RUNNABLE = "java.lang.Runnable#run()";
    static final String TASK = "x.Task#run()";
    static final String EXEC = "x.Exec#go()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    @BeforeEach
    void graph() {
        at.type("x.Shape", "Shape.java", 1, 10)
                .method(SHAPE, "Shape.java", 2, 2)
                .type("x.Circle", "Circle.java", 1, 10)
                .method(CIRCLE, "Circle.java", 2, 4)
                .method("x.Circle#<init>()", "Circle.java", 6, 8)
                .type("x.Square", "Square.java", 1, 10)
                .method(SQUARE, "Square.java", 2, 4)
                .override(CIRCLE, SHAPE)
                .override(SQUARE, SHAPE)
                .type("x.Report", "Report.java", 1, 30)
                .method(TOTAL, "Report.java", 2, 8)
                .method(CIRCLE_ONLY, "Report.java", 10, 14)
                .method(BOTH, "Report.java", 16, 22)
                .call(TOTAL, SHAPE, "Report.java", 4)
                .call(CIRCLE_ONLY, CIRCLE, "Report.java", 12)
                .call(BOTH, SHAPE, "Report.java", 17)
                .call(BOTH, CIRCLE, "Report.java", 20)
                .iface("x.I", "I.java", 1, 3)
                .method(I, "I.java", 2, 2)
                .type("x.A", "A.java", 1, 5)
                .method(A, "A.java", 2, 4)
                .type("x.C", "C.java", 1, 5)
                .method(CM, "C.java", 2, 4)
                .override(A, I)
                .override(CM, A)
                .type("x.U", "U.java", 1, 10)
                .method(VIA_I, "U.java", 2, 4)
                .method(VIA_A, "U.java", 6, 8)
                .call(VIA_I, I, "U.java", 3)
                .call(VIA_A, A, "U.java", 7)
                .type("x.Task", "Task.java", 1, 5)
                .method(TASK, "Task.java", 2, 4)
                .override(TASK, RUNNABLE)
                .type("x.Exec", "Exec.java", 1, 5)
                .method(EXEC, "Exec.java", 2, 4)
                .call(EXEC, RUNNABLE, "Exec.java", 3);
    }

    @Test
    void callersOfAnOverrideIncludeCallsThroughTheAbstractMethod() {
        assertThat(intel.callers(C, s(CIRCLE), 1))
                .containsExactly(
                        new CallSite(
                                s(TOTAL),
                                s(CIRCLE),
                                RepoPath.of("Report.java"),
                                4,
                                ReferenceKind.CALL,
                                Confidence.DISPATCH,
                                Optional.of(s(SHAPE)),
                                1),
                        new CallSite(
                                s(CIRCLE_ONLY),
                                s(CIRCLE),
                                RepoPath.of("Report.java"),
                                12,
                                ReferenceKind.CALL,
                                Confidence.RESOLVED,
                                Optional.empty(),
                                1),
                        new CallSite(
                                s(BOTH),
                                s(CIRCLE),
                                RepoPath.of("Report.java"),
                                20,
                                ReferenceKind.CALL,
                                Confidence.RESOLVED,
                                Optional.empty(),
                                1));
    }

    @Test
    void aCallerWithADirectAndADispatchCallKeepsTheDirectOneEvenWhenItComesLater() {
        assertThat(intel.callers(C, s(CIRCLE), 1))
                .filteredOn(c -> c.caller().equals(s(BOTH)))
                .extracting(CallSite::line, CallSite::confidence)
                .containsExactly(tuple(20, Confidence.RESOLVED));
    }

    @Test
    void callersOfTheAbstractMethodAreNotExpandedDownwards() {
        assertThat(intel.callers(C, s(SHAPE), 1))
                .extracting(CallSite::caller, CallSite::line, CallSite::confidence, CallSite::via)
                .containsExactly(
                        tuple(s(TOTAL), 4, Confidence.RESOLVED, Optional.empty()),
                        tuple(s(BOTH), 17, Confidence.RESOLVED, Optional.empty()));
    }

    @Test
    void siblingOverridesShareTheDispatchCallers() {
        assertThat(intel.callers(C, s(SQUARE), 1))
                .extracting(CallSite::caller, CallSite::callee, CallSite::confidence, CallSite::via)
                .containsExactly(
                        tuple(s(TOTAL), s(SQUARE), Confidence.DISPATCH, Optional.of(s(SHAPE))),
                        tuple(s(BOTH), s(SQUARE), Confidence.DISPATCH, Optional.of(s(SHAPE))));
    }

    @Test
    void dispatchReachesThroughSeveralLevelsOfOverride() {
        assertThat(intel.callers(C, s(CM), 1))
                .extracting(CallSite::caller, CallSite::confidence, CallSite::via)
                .containsExactly(
                        tuple(s(VIA_I), Confidence.DISPATCH, Optional.of(s(I))),
                        tuple(s(VIA_A), Confidence.DISPATCH, Optional.of(s(A))));
        assertThat(intel.callers(C, s(A), 1))
                .extracting(CallSite::caller, CallSite::confidence, CallSite::via)
                .containsExactly(
                        tuple(s(VIA_I), Confidence.DISPATCH, Optional.of(s(I))),
                        tuple(s(VIA_A), Confidence.RESOLVED, Optional.empty()));
    }

    @Test
    void libraryInterfacesAreNotExpanded() {
        assertThat(intel.callers(C, s(TASK), 5)).isEmpty();
        assertThat(intel.callers(C, s(RUNNABLE), 1))
                .extracting(CallSite::caller)
                .containsExactly(s(EXEC));
    }

    @Test
    void aMethodReferenceToTheAbstractMethodDispatchesToOverrides() {
        at.type("x.Registry", "Registry.java", 1, 9)
                .method("x.Registry#init()", "Registry.java", 2, 8)
                .methodRef("x.Registry#init()", SHAPE, "Registry.java", 5);
        assertThat(intel.callers(C, s(CIRCLE), 1))
                .filteredOn(c -> c.caller().equals(s("x.Registry#init()")))
                .extracting(CallSite::kind, CallSite::confidence, CallSite::via)
                .containsExactly(tuple(ReferenceKind.METHOD_REF, Confidence.DISPATCH, Optional.of(s(SHAPE))));
    }

    @Test
    void aCallMatchedByNameStaysANameMatchThroughDispatch() {
        at.type("x.Guess", "Guess.java", 1, 9)
                .method("x.Guess#g()", "Guess.java", 2, 8)
                .reference(ref("x.Guess#g()", SHAPE, ReferenceKind.CALL, "Guess.java", 4, 1, Confidence.NAME));
        assertThat(intel.callers(C, s(CIRCLE), 1))
                .filteredOn(c -> c.caller().equals(s("x.Guess#g()")))
                .extracting(CallSite::confidence, CallSite::via)
                .containsExactly(tuple(Confidence.NAME, Optional.of(s(SHAPE))));
        assertThat(intel.callers(C, s(SHAPE), 1))
                .filteredOn(c -> c.caller().equals(s("x.Guess#g()")))
                .extracting(CallSite::confidence, CallSite::via)
                .containsExactly(tuple(Confidence.NAME, Optional.empty()));
    }

    @Test
    void aDirectCallMatchedByNameLosesToADispatchCallThatResolved() {
        at.type("x.Mixed", "Mixed.java", 1, 9)
                .method("x.Mixed#m()", "Mixed.java", 2, 8)
                .reference(ref("x.Mixed#m()", CIRCLE, ReferenceKind.CALL, "Mixed.java", 3, 1, Confidence.NAME))
                .call("x.Mixed#m()", SHAPE, "Mixed.java", 6);
        assertThat(intel.callers(C, s(CIRCLE), 1))
                .filteredOn(c -> c.caller().equals(s("x.Mixed#m()")))
                .extracting(CallSite::line, CallSite::confidence)
                .containsExactly(tuple(6, Confidence.DISPATCH));
    }

    @Test
    void constructorCallsAreCallersButTypeUsesAndFieldAccessAreNot() {
        at.type("x.Factory", "Factory.java", 1, 9)
                .method("x.Factory#make()", "Factory.java", 2, 8)
                .reference(
                        ref("x.Factory#make()", "x.Circle#<init>()", ReferenceKind.CONSTRUCTOR_CALL, "Factory.java", 3))
                .reference(ref("x.Factory#make()", CIRCLE, ReferenceKind.TYPE_USE, "Factory.java", 4))
                .reference(ref("x.Factory#make()", CIRCLE, ReferenceKind.FIELD_ACCESS, "Factory.java", 5));
        assertThat(intel.callers(C, s("x.Circle#<init>()"), 1))
                .extracting(CallSite::caller, CallSite::kind, CallSite::confidence)
                .containsExactly(tuple(s("x.Factory#make()"), ReferenceKind.CONSTRUCTOR_CALL, Confidence.RESOLVED));
        assertThat(intel.callers(C, s(CIRCLE), 1)).extracting(CallSite::caller).doesNotContain(s("x.Factory#make()"));
    }
}
