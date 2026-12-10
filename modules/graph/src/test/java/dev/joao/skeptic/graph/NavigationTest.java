package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.D;
import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Definition, hover, references and callees, including references the index could not resolve.
 *
 * <pre>
 * Doc.java  1-20 x.Doc
 *           3-10 x.Doc#run(): line 5 col 9 calls helper, line 6 col 9 calls java.util.List#size() (not indexed),
 *                 line 7 col 9 calls x.Missing#go() by name, line 8 reads x.Doc#count, line 9 uses type x.Doc
 *           12-15 x.Doc#helper(java.lang.String), with Javadoc
 * </pre>
 */
class NavigationTest {
    static final RepoPath DOC = RepoPath.of("Doc.java");
    static final String RUN = "x.Doc#run()";
    static final String HELPER = "x.Doc#helper(java.lang.String)";
    static final String SIZE = "java.util.List#size()";
    static final String MISSING = "x.Missing#go()";

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    static final SymbolFact HELPER_FACT = new SymbolFact(
            s(HELPER),
            SymbolKind.METHOD,
            "helper",
            "private int helper(String s)",
            Optional.of("Adds one."),
            new SourceLocation(DOC, LineRange.of(12, 15)),
            new NamePosition(14, 17, 23),
            Optional.of(s("x.Doc")),
            Set.of("private"),
            List.of());

    @BeforeEach
    void graph() {
        at.type("x.Doc", "Doc.java", 1, 20)
                .method(RUN, "Doc.java", 3, 10)
                .symbol(HELPER_FACT)
                .reference(ref(RUN, HELPER, ReferenceKind.CALL, "Doc.java", 5, 9, Confidence.RESOLVED))
                .reference(ref(RUN, SIZE, ReferenceKind.CALL, "Doc.java", 6, 9, Confidence.RESOLVED))
                .reference(ref(RUN, MISSING, ReferenceKind.CALL, "Doc.java", 7, 9, Confidence.NAME))
                .reference(ref(RUN, "x.Doc#count", ReferenceKind.FIELD_ACCESS, "Doc.java", 8, 9, Confidence.RESOLVED))
                .reference(ref(RUN, "x.Doc", ReferenceKind.TYPE_USE, "Doc.java", 9, 9, Confidence.RESOLVED));
    }

    @Test
    void definitionFollowsTheReferenceUnderTheCursor() {
        assertThat(intel.definition(C, DOC, 5, 9)).contains(HELPER_FACT);
        assertThat(intel.definition(C, DOC, 5, 18)).contains(HELPER_FACT);
    }

    /**
     * Wave M3b review, N20-4: ranges end exclusive and Monaco sends the caret as it is, so a caret just after a name
     * (where a double-click leaves it) was on nothing. It is on that name when nothing starts there.
     */
    @Test
    void aPositionJustAfterANameIsOnThatName() {
        assertThat(intel.definition(C, DOC, 5, 19)).contains(HELPER_FACT);
        assertThat(intel.target(C, DOC, 5, 19)).contains(s(HELPER));
        assertThat(intel.hover(C, DOC, 5, 19)).map(h -> h.symbol().id()).contains(s(HELPER));
        assertThat(intel.target(C, DOC, 14, 23)).contains(s(HELPER));
        // Where another reference starts, that one wins
        at.reference(ref(RUN, SIZE, ReferenceKind.CALL, "Doc.java", 5, 19, Confidence.RESOLVED));
        assertThat(intel.target(C, DOC, 5, 19)).contains(s(SIZE));
    }

    /**
     * Off any reference, a position is a declaration only on that declaration's name: a local, a parameter or a
     * keyword in a body is not the enclosing method (APP4-5).
     */
    @Test
    void besideAReferenceInABodyThereIsNoDefinition() {
        assertThat(intel.definition(C, DOC, 5, 8)).isEmpty();
        assertThat(intel.definition(C, DOC, 5, 20)).isEmpty();
        assertThat(intel.definition(C, DOC, 13, 1)).isEmpty();
        assertThat(intel.definition(C, DOC, 2, 1)).isEmpty();
        assertThat(intel.hover(C, DOC, 13, 1)).isEmpty();
    }

    @Test
    void onADeclarationsNameTheDefinitionIsTheDeclaration() {
        // helper's name is at line 14, columns 17 to 22
        assertThat(intel.definition(C, DOC, 14, 17)).contains(HELPER_FACT);
        assertThat(intel.definition(C, DOC, 14, 22)).contains(HELPER_FACT);
        assertThat(intel.definition(C, DOC, 14, 16)).isEmpty();
        // Just after the name (its exclusive end), where a double-click leaves the caret and nothing starts: the name,
        // as IntelliJ takes it (wave M3b review, N20-4)
        assertThat(intel.definition(C, DOC, 14, 23)).contains(HELPER_FACT);
        assertThat(intel.definition(C, DOC, 14, 24)).isEmpty();
        // InMemoryCodeFacts puts a type's or method's name at column 1 of its first line
        assertThat(intel.definition(C, DOC, 1, 1)).map(SymbolFact::id).contains(s("x.Doc"));
        assertThat(intel.definition(C, DOC, 3, 2)).map(SymbolFact::id).contains(s(RUN));
    }

    @Test
    void theDeclarationAroundHonoursTheColumnOnASharedLine() {
        // Two lambdas on line 4 of run(): columns 10 to 19 and 25 to 39, each named by its first two columns
        SymbolFact first = lambda(RUN + "$lambda1", 10);
        SymbolFact second = lambda(RUN + "$lambda2", 25);
        at.symbol(first, 10, 20).symbol(second, 25, 40);

        assertThat(intel.definition(C, DOC, 4, 10)).map(SymbolFact::id).contains(first.id());
        assertThat(intel.definition(C, DOC, 4, 11)).map(SymbolFact::id).contains(first.id());
        assertThat(intel.definition(C, DOC, 4, 26)).map(SymbolFact::id).contains(second.id());
        assertThat(intel.definition(C, DOC, 4, 12))
                .as("just after the first's name")
                .map(SymbolFact::id)
                .contains(first.id());
        assertThat(intel.definition(C, DOC, 4, 13))
                .as("inside the first, off its name")
                .isEmpty();
        assertThat(intel.definition(C, DOC, 4, 9)).as("in run(), off its name").isEmpty();
        assertThat(intel.definition(C, DOC, 4, 40)).isEmpty();
    }

    private static SymbolFact lambda(String id, int column) {
        return new SymbolFact(
                s(id),
                SymbolKind.LAMBDA,
                "lambda",
                "() ->",
                Optional.empty(),
                new SourceLocation(DOC, LineRange.of(4, 4)),
                new NamePosition(4, column, column + 2),
                Optional.of(s(RUN)),
                Set.of(),
                List.of());
    }

    @Test
    void anUnknownSymbolIsAbsentRatherThanNull() {
        assertThat(facts.symbol(C, s("x.Nope"))).isEmpty();
        assertThat(facts.symbol(D, s(RUN))).isEmpty();
        assertThat(facts.symbol(C, s(RUN))).isPresent();
    }

    @Test
    void nothingOutsideAnyDeclarationOrCommit() {
        assertThat(intel.definition(C, DOC, 30, 1)).isEmpty();
        assertThat(intel.definition(C, RepoPath.of("Other.java"), 5, 9)).isEmpty();
        assertThat(intel.definition(D, DOC, 5, 9)).isEmpty();
        assertThat(intel.hover(D, DOC, 5, 9)).isEmpty();
    }

    @Test
    void aReferenceOutsideTheIndexHasNoDefinitionRatherThanTheEnclosingMethod() {
        assertThat(intel.definition(C, DOC, 6, 10)).isEmpty();
        assertThat(intel.definition(C, DOC, 7, 10)).isEmpty();
        assertThat(intel.hover(C, DOC, 6, 10)).isEmpty();
    }

    @Test
    void hoverShowsSignatureAndJavadoc() {
        assertThat(intel.hover(C, DOC, 5, 9))
                .contains(new Hover(HELPER_FACT, "private int helper(String s)", Optional.of("Adds one.")));
        assertThat(intel.hover(C, DOC, 3, 1)).hasValueSatisfying(h -> {
            assertThat(h.symbol().id()).isEqualTo(s(RUN));
            assertThat(h.signature()).isEqualTo("run");
            assertThat(h.javadoc()).isEmpty();
        });
    }

    @Test
    void referencesAreEveryKindSortedByPathThenLine() {
        at.method("x.A#a()", "A.java", 1, 9)
                .reference(ref("x.A#a()", HELPER, ReferenceKind.METHOD_REF, "A.java", 4))
                .method("x.Z#z()", "Z.java", 1, 9)
                .reference(ref("x.Z#z()", HELPER, ReferenceKind.TYPE_USE, "Z.java", 2));
        assertThat(intel.references(C, s(HELPER)))
                .extracting(ReferenceFact::from, ReferenceFact::kind)
                .containsExactly(
                        tuple(s("x.A#a()"), ReferenceKind.METHOD_REF),
                        tuple(s(RUN), ReferenceKind.CALL),
                        tuple(s("x.Z#z()"), ReferenceKind.TYPE_USE));
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 2, 10)).references(C, s(HELPER)))
                .extracting(ReferenceFact::from)
                .containsExactly(s("x.A#a()"), s(RUN));
        assertThat(intel.references(C, s(SIZE))).hasSize(1);
        assertThat(intel.references(D, s(HELPER))).isEmpty();
    }

    @Test
    void calleesAreCallsInSourceOrderWithUnresolvedTargetsAsTheyAre() {
        assertThat(intel.callees(C, s(RUN)))
                .containsExactly(
                        new CallSite(
                                s(RUN),
                                s(HELPER),
                                DOC,
                                5,
                                ReferenceKind.CALL,
                                Confidence.RESOLVED,
                                Optional.empty(),
                                1),
                        new CallSite(
                                s(RUN), s(SIZE), DOC, 6, ReferenceKind.CALL, Confidence.RESOLVED, Optional.empty(), 1),
                        new CallSite(
                                s(RUN), s(MISSING), DOC, 7, ReferenceKind.CALL, Confidence.NAME, Optional.empty(), 1));
    }

    @Test
    void calleesIncludeConstructorCallsAndMethodReferencesAndAreCapped() {
        at.reference(ref(RUN, "x.Doc#<init>()", ReferenceKind.CONSTRUCTOR_CALL, "Doc.java", 4))
                .reference(ref(RUN, HELPER, ReferenceKind.METHOD_REF, "Doc.java", 10));
        assertThat(intel.callees(C, s(RUN)))
                .extracting(CallSite::callee, CallSite::kind)
                .startsWith(tuple(s("x.Doc#<init>()"), ReferenceKind.CONSTRUCTOR_CALL))
                .endsWith(tuple(s(HELPER), ReferenceKind.METHOD_REF))
                .hasSize(5);
        assertThat(new GraphCodeIntel(facts, new GraphLimits(16, 2, 10)).callees(C, s(RUN)))
                .extracting(CallSite::line)
                .containsExactly(4, 5);
    }

    @Test
    void unresolvedCallsAreCallersWithTheirOwnConfidenceAndAreNotExpanded() {
        assertThat(intel.callers(C, s(MISSING), 3))
                .extracting(CallSite::caller, CallSite::confidence, CallSite::via)
                .containsExactly(tuple(s(RUN), Confidence.NAME, Optional.empty()));
    }
}
