package dev.joao.skeptic.overlay.internal.propose;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Each edge kind confirmed by the index, and what does not confirm it. */
class EdgesTest {
    static final CommitSha AT = CommitSha.of("c".repeat(40));
    static final String FILE = "a/A.java";
    static final String RUN = "a.A#run()";
    static final String LAMBDA = "a.A#run()$lambda1";
    static final String ANON = "a.A#run()$1";
    static final String ANON_CALL = "a.A#run()$1#call()";
    static final String TARGET = "a.B#target()";
    static final String PORT = "a.Port#go()";
    static final String IMPL = "a.Impl#go()";
    static final String SUB = "a.Sub#go()";

    private final InMemoryCodeFacts facts = new InMemoryCodeFacts();

    private Edges edges() {
        return edges(8, 5_000);
    }

    private Edges edges(int depth, int nodes) {
        return new Edges(facts, AT, depth, nodes);
    }

    private InMemoryCodeFacts.CommitFacts at() {
        return facts.at(AT).method(RUN, FILE, 1, 20);
    }

    private static ReferenceFact ref(String from, String to, ReferenceKind kind, Confidence confidence) {
        return new ReferenceFact(SymbolId.of(from), SymbolId.of(to), kind, RepoPath.of(FILE), 2, 1, 2, 5, confidence);
    }

    private Optional<String> check(String from, String to, String edge) {
        return edges().check(SymbolId.of(from), SymbolId.of(to), edge, Optional.empty());
    }

    @Test
    void aCallMadeInsideALambdaIsTheMethods() {
        at().method(LAMBDA, FILE, 3, 4)
                .reference(ref(RUN, LAMBDA, ReferenceKind.CONTAINS_LAMBDA, Confidence.RESOLVED))
                .call(LAMBDA, TARGET, FILE, 3);

        assertThat(check(RUN, TARGET, "call")).isEmpty();
        assertThat(check(RUN, LAMBDA, "ref"))
                .as("the lambda itself is a ref step")
                .isEmpty();
    }

    @Test
    void aCallMadeInAnAnonymousClassIsTheMethods() {
        at().type(ANON, FILE, 5, 9)
                .method(ANON_CALL, FILE, 6, 8)
                .reference(ref(RUN, ANON, ReferenceKind.CONTAINS_CLASS, Confidence.RESOLVED))
                .call(ANON_CALL, TARGET, FILE, 7);

        assertThat(check(RUN, TARGET, "call")).isEmpty();
    }

    @Test
    void aCallElsewhereIsNotTheMethods() {
        at().method("a.A#other()", FILE, 30, 40).call("a.A#other()", TARGET, FILE, 31);

        assertThat(check(RUN, TARGET, "call")).contains("no resolved call");
    }

    @Test
    void superAndConstructorCallsAreCalls() {
        at().superCall(RUN, TARGET, FILE, 2)
                .reference(ref(RUN, "a.C#C()", ReferenceKind.CONSTRUCTOR_CALL, Confidence.RESOLVED));

        assertThat(check(RUN, TARGET, "call")).isEmpty();
        assertThat(check(RUN, "a.C#C()", "call")).isEmpty();
    }

    @Test
    void aMethodReferenceIsNoCallAndATypeUseIsNothing() {
        at().methodRef(RUN, TARGET, FILE, 2).reference(ref(RUN, "a.T", ReferenceKind.TYPE_USE, Confidence.RESOLVED));

        assertThat(check(RUN, TARGET, "call")).isPresent();
        assertThat(check(RUN, "a.T", "call")).isPresent();
        assertThat(check(RUN, "a.T", "ref")).isPresent();
        assertThat(check(RUN, "a.T", "skip")).isPresent();
    }

    @Test
    void dispatchFollowsOverridesTransitivelyThroughCallsAndReferences() {
        at().override(IMPL, PORT).override(SUB, IMPL).call(RUN, PORT, FILE, 2);

        assertThat(check(RUN, IMPL, "dispatch")).isEmpty();
        assertThat(check(RUN, SUB, "dispatch")).isEmpty();
        assertThat(check(RUN, PORT, "dispatch"))
                .as("a method does not override itself")
                .isPresent();
    }

    @Test
    void dispatchThroughAMethodReference() {
        at().override(IMPL, PORT).methodRef(RUN, PORT, FILE, 2);

        assertThat(check(RUN, IMPL, "dispatch")).isEmpty();
    }

    @Test
    void dispatchNeedsAResolvedCall() {
        at().override(IMPL, PORT).reference(ref(RUN, PORT, ReferenceKind.CALL, Confidence.NAME));

        assertThat(check(RUN, IMPL, "dispatch")).contains("no resolved call to a method it overrides");
    }

    @Test
    void viaWhenTheWrapperReachesTheStep() {
        at().method("a.W#wrap()", FILE, 50, 60).call(RUN, "a.W#wrap()", FILE, 2).call("a.W#wrap()", TARGET, FILE, 55);

        assertThat(edges().check(SymbolId.of(RUN), SymbolId.of(TARGET), "via", Optional.of(SymbolId.of("a.W#wrap()"))))
                .isEmpty();
        assertThat(edges().check(
                                SymbolId.of(RUN),
                                SymbolId.of("a.X#y()"),
                                "via",
                                Optional.of(SymbolId.of("a.W#wrap()"))))
                .contains("neither it nor the wrapper W#wrap reaches the next step");
    }

    @Test
    void skipIgnoresMatchesByName() {
        at().reference(ref(RUN, TARGET, ReferenceKind.CALL, Confidence.NAME));

        assertThat(check(RUN, TARGET, "skip")).contains("not reachable within 8 calls");
    }

    @Test
    void skipStopsAtTheNodeBound() {
        at().call(RUN, "a.M#one()", FILE, 2)
                .call("a.M#one()", "a.M#two()", FILE, 3)
                .call("a.M#two()", TARGET, FILE, 4);

        assertThat(edges(8, 5_000).check(SymbolId.of(RUN), SymbolId.of(TARGET), "skip", Optional.empty()))
                .isEmpty();
        assertThat(edges(2, 5_000).check(SymbolId.of(RUN), SymbolId.of(TARGET), "skip", Optional.empty()))
                .isPresent();
        assertThat(edges(8, 1).check(SymbolId.of(RUN), SymbolId.of(TARGET), "skip", Optional.empty()))
                .isPresent();
    }

    @Test
    void anUnknownEdgeKindNeverHolds() {
        at().call(RUN, TARGET, FILE, 2);

        assertThat(check(RUN, TARGET, "teleport")).contains("is not an edge kind");
    }
}
