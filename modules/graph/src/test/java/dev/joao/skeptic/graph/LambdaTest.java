package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Lambdas and anonymous classes run on behalf of the method that holds them.
 *
 * <pre>
 * Api#handle (GraphQL query) ─► Service#run (line 3 of Api.java)
 * Service#run ⊃ $lambda1 (line 4) ⊃ $lambda2 (line 6) ─► Service#helper
 * Service#run ⊃ new Service$1 (line 9), Service$1#run ─► Service#other
 * </pre>
 */
class LambdaTest {
    static final String API = "x.Api#handle()";
    static final String RUN = "x.Service#run()";
    static final String LAMBDA1 = "x.Service#run()$lambda1";
    static final String LAMBDA2 = "x.Service#run()$lambda2";
    static final String ANON = "x.Service$1";
    static final String ANON_RUN = "x.Service$1#run()";
    static final String HELPER = "x.Service#helper()";
    static final String OTHER = "x.Service#other()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    @BeforeEach
    void graph() {
        at.type("x.Api", "Api.java", 1, 10)
                .method(API, "Api.java", 2, 5)
                .call(API, RUN, "Api.java", 3)
                .entryPoint(API, EntryPointKind.GRAPHQL_QUERY, "GraphQL query handle")
                .type("x.Service", "Service.java", 1, 40)
                .method(RUN, "Service.java", 2, 12)
                .symbol(SymbolKind.LAMBDA, LAMBDA1, "Service.java", 4, 8)
                .symbol(SymbolKind.LAMBDA, LAMBDA2, "Service.java", 6, 6)
                .symbol(SymbolKind.ANONYMOUS_CLASS, ANON, "Service.java", 9, 11)
                .method(ANON_RUN, "Service.java", 10, 10)
                .method(HELPER, "Service.java", 20, 22)
                .method(OTHER, "Service.java", 24, 26)
                .reference(ref(RUN, LAMBDA1, ReferenceKind.CONTAINS_LAMBDA, "Service.java", 4, 20, Confidence.RESOLVED))
                .reference(ref(
                        LAMBDA1, LAMBDA2, ReferenceKind.CONTAINS_LAMBDA, "Service.java", 6, 10, Confidence.RESOLVED))
                .reference(ref(LAMBDA2, HELPER, ReferenceKind.CALL, "Service.java", 6, 30, Confidence.RESOLVED))
                .reference(ref(RUN, ANON, ReferenceKind.CONTAINS_CLASS, "Service.java", 9))
                .reference(ref(ANON_RUN, OTHER, ReferenceKind.CALL, "Service.java", 10));
    }

    @Test
    void theMethodsHoldingALambdaAreCallersAtTheLambdasDepth() {
        assertThat(intel.callers(C, s(HELPER), 1))
                .extracting(CallSite::caller, CallSite::callee, CallSite::kind, CallSite::line, CallSite::depth)
                .containsExactly(
                        tuple(s(RUN), s(LAMBDA1), ReferenceKind.CONTAINS_LAMBDA, 4, 1),
                        tuple(s(LAMBDA1), s(LAMBDA2), ReferenceKind.CONTAINS_LAMBDA, 6, 1),
                        tuple(s(LAMBDA2), s(HELPER), ReferenceKind.CALL, 6, 1));
    }

    @Test
    void callersOfTheHoldingMethodComeOneLevelUp() {
        assertThat(intel.callers(C, s(HELPER), 2))
                .extracting(CallSite::caller, CallSite::callee, CallSite::depth)
                .endsWith(tuple(s(API), s(RUN), 2))
                .hasSize(4);
    }

    @Test
    void theCallerOfALambdaIsItsMethod() {
        assertThat(intel.callers(C, s(LAMBDA1), 1))
                .extracting(CallSite::caller, CallSite::kind, CallSite::depth)
                .containsExactly(tuple(s(RUN), ReferenceKind.CONTAINS_LAMBDA, 1));
        assertThat(intel.callers(C, s(LAMBDA1), 2))
                .extracting(CallSite::caller, CallSite::depth)
                .containsExactly(tuple(s(RUN), 1), tuple(s(API), 2));
    }

    @Test
    void theMethodCreatingAnAnonymousClassCallsItsMethods() {
        assertThat(intel.callers(C, s(OTHER), 2))
                .extracting(CallSite::caller, CallSite::callee, CallSite::kind, CallSite::depth)
                .containsExactly(
                        tuple(s(RUN), s(ANON_RUN), ReferenceKind.CONTAINS_CLASS, 1),
                        tuple(s(ANON_RUN), s(OTHER), ReferenceKind.CALL, 1),
                        tuple(s(API), s(RUN), ReferenceKind.CALL, 2));
    }

    @Test
    void anOrdinaryMethodHasNoContainer() {
        at.type("x.Plain", "Plain.java", 1, 9)
                .method("x.Plain#p()", "Plain.java", 2, 4)
                .call("x.Plain#p()", HELPER, "Plain.java", 3);
        assertThat(intel.callers(C, s("x.Plain#p()"), 3)).isEmpty();
    }

    @Test
    void calleesListLambdasAndTheMethodsOfAnonymousClassesButNotWhatTheyCall() {
        assertThat(intel.callees(C, s(RUN)))
                .extracting(CallSite::caller, CallSite::callee, CallSite::kind, CallSite::line, CallSite::depth)
                .containsExactly(
                        tuple(s(RUN), s(LAMBDA1), ReferenceKind.CONTAINS_LAMBDA, 4, 1),
                        tuple(s(RUN), s(ANON_RUN), ReferenceKind.CONTAINS_CLASS, 9, 1));
        assertThat(intel.callees(C, s(LAMBDA2))).extracting(CallSite::callee).containsExactly(s(HELPER));
    }

    @Test
    void pathsSkipContainmentSteps() {
        assertThat(intel.pathsToEntryPoints(C, s(HELPER), 5))
                .singleElement()
                .extracting(EntryPath::steps)
                .satisfies(steps -> assertThat(steps)
                        .extracting(CallSite::caller, CallSite::callee)
                        .containsExactly(tuple(s(API), s(RUN)), tuple(s(LAMBDA2), s(HELPER))));
        assertThat(intel.pathsToEntryPoints(C, s(OTHER), 5).getFirst().steps())
                .extracting(CallSite::caller, CallSite::callee)
                .containsExactly(tuple(s(API), s(RUN)), tuple(s(ANON_RUN), s(OTHER)));
    }

    @Test
    void aLambdaThatIsAnEntryPointEndsTheSearch() {
        at.entryPoint(LAMBDA1, EntryPointKind.BACKGROUND, "Scheduled task in Service#run");
        assertThat(intel.callers(C, s(HELPER), 5)).extracting(CallSite::caller).containsExactly(s(LAMBDA1), s(LAMBDA2));
        assertThat(intel.pathsToEntryPoints(C, s(HELPER), 5))
                .extracting(p -> p.entryPoint().symbol(), p -> p.steps().size())
                .containsExactly(tuple(s(LAMBDA1), 1));
    }
}
