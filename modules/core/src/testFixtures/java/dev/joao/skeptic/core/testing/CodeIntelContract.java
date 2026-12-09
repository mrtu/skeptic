package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What {@link CodeIntel} must compute from {@link CodeFacts} (DESIGN §9.4), over this graph at {@link #HEAD}:
 *
 * <pre>
 * Api#handle (GraphQL query) ─► Service#run ─► Store#save   (interface)
 * ServiceTest#runs (test) ───►  Service#run      ▲ overridden by SqlStore#save, MemStore#save
 * Outer#call ─► Api#handle                       Service#run ─ref─► Service#helper
 * </pre>
 *
 * At {@link #BASE}, {@code Service#run} called {@code SqlStore#save} directly instead of the interface.
 */
public abstract class CodeIntelContract {
    public static final CommitSha BASE = CommitSha.of("b".repeat(40));
    public static final CommitSha HEAD = CommitSha.of("e".repeat(40));

    static final String API = "x.Api#handle()";
    static final String RUN = "x.Service#run()";
    static final String HELPER = "x.Service#helper()";
    static final String SAVE = "x.Store#save()";
    static final String SQL_SAVE = "x.SqlStore#save()";
    static final String MEM_SAVE = "x.MemStore#save()";
    static final String TEST = "x.ServiceTest#runs()";
    static final String OUTER = "x.Outer#call()";

    /** A {@link CodeIntel} over {@code facts}. */
    protected abstract CodeIntel intel(CodeFacts facts);

    protected CodeIntel intel;

    /** The facts {@link #intel} reads. */
    protected InMemoryCodeFacts facts = new InMemoryCodeFacts();

    @BeforeEach
    void buildGraph() {
        facts = new InMemoryCodeFacts();
        for (CommitSha c : new CommitSha[] {BASE, HEAD}) {
            facts.at(c)
                    .type("x.Api", "Api.java", 1, 10)
                    .method(API, "Api.java", 2, 5)
                    .type("x.Service", "Service.java", 1, 20)
                    .method(RUN, "Service.java", 2, 8)
                    .method(HELPER, "Service.java", 10, 12)
                    .iface("x.Store", "Store.java", 1, 3)
                    .method(SAVE, "Store.java", 2, 2)
                    .type("x.SqlStore", "SqlStore.java", 1, 5)
                    .method(SQL_SAVE, "SqlStore.java", 2, 4)
                    .type("x.MemStore", "MemStore.java", 1, 5)
                    .method(MEM_SAVE, "MemStore.java", 2, 4)
                    .type("x.ServiceTest", "ServiceTest.java", 1, 9)
                    .method(TEST, "ServiceTest.java", 2, 6)
                    .type("x.Outer", "Outer.java", 1, 9)
                    .method(OUTER, "Outer.java", 2, 6)
                    .override(SQL_SAVE, SAVE)
                    .override(MEM_SAVE, SAVE)
                    .call(API, RUN, "Api.java", 3)
                    .call(TEST, RUN, "ServiceTest.java", 4)
                    .call(OUTER, API, "Outer.java", 4)
                    .methodRef(RUN, HELPER, "Service.java", 5)
                    .entryPoint(API, EntryPointKind.GRAPHQL_QUERY, "GraphQL query handle")
                    .entryPoint(TEST, EntryPointKind.TEST, "Test ServiceTest#runs");
        }
        facts.at(BASE).call(RUN, SQL_SAVE, "Service.java", 4);
        facts.at(HEAD).call(RUN, SAVE, "Service.java", 4);
        intel = intel(facts);
    }

    private static SymbolId s(String id) {
        return SymbolId.of(id);
    }

    @Test
    void definitionAndHoverOnADeclarationsNameAnswerIt() {
        // InMemoryCodeFacts puts a method's name at column 1 of its first line
        assertThat(intel.definition(HEAD, RepoPath.of("Service.java"), 10, 1))
                .map(SymbolFact::id)
                .contains(s(HELPER));
        assertThat(intel.hover(HEAD, RepoPath.of("Service.java"), 10, 2))
                .hasValueSatisfying(h -> assertThat(h.symbol().kind()).isEqualTo(SymbolKind.METHOD));
        assertThat(intel.target(HEAD, RepoPath.of("Service.java"), 10, 1)).contains(s(HELPER));
    }

    /** A local, a parameter or a keyword inside a body is not the enclosing method (APP4-5). */
    @Test
    void aPositionInsideABodyButOffAnyNameAndAnyUseAnswersNothing() {
        assertThat(intel.definition(HEAD, RepoPath.of("Service.java"), 11, 5)).isEmpty();
        assertThat(intel.hover(HEAD, RepoPath.of("Service.java"), 11, 5)).isEmpty();
        assertThat(intel.target(HEAD, RepoPath.of("Service.java"), 11, 5)).isEmpty();
        // Past the end of the name on the declaration's own line
        assertThat(intel.definition(HEAD, RepoPath.of("Service.java"), 10, 40)).isEmpty();
    }

    @Test
    void aUseOfASymbolOutsideTheIndexHasATargetButNoDefinition() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        facts.at(HEAD).type("x.Service", "Service.java", 1, 20).method(RUN, "Service.java", 2, 8);
        facts.at(HEAD).call(RUN, "java.util.List#size()", "Service.java", 4);
        CodeIntel library = intel(facts);

        assertThat(library.definition(HEAD, RepoPath.of("Service.java"), 4, 3)).isEmpty();
        assertThat(library.target(HEAD, RepoPath.of("Service.java"), 4, 3)).contains(s("java.util.List#size()"));
    }

    @Test
    void readingGivenFactsAnswersAsTheseFacts() {
        CodeIntel same = intel.reading(facts);

        assertThat(same.callers(HEAD, s(SQL_SAVE), 8)).isEqualTo(intel.callers(HEAD, s(SQL_SAVE), 8));
        PathResult paths = facts.snapshot(f -> intel.reading(f).searchPaths(HEAD, s(MEM_SAVE), 8));
        GraphDiff diff = facts.snapshot(f -> intel.reading(f).graphDiff(BASE, HEAD, Optional.empty()));

        assertThat(paths).isEqualTo(intel.searchPaths(HEAD, s(MEM_SAVE), 8));
        assertThat(diff).isEqualTo(intel.graphDiff(BASE, HEAD, Optional.empty()));
    }

    @Test
    void pathsSayWhichEntryPointKindsTheIndexRecorded() {
        PathResult found = intel.searchPaths(HEAD, s(MEM_SAVE), 8);

        assertThat(found.recordedKinds()).containsExactlyInAnyOrder(EntryPointKind.GRAPHQL_QUERY, EntryPointKind.TEST);
        assertThat(found.testsFromAnnotations()).isFalse();
        assertThat(found.onlyMainRecorded()).isFalse();
    }

    /**
     * Until IDX-2 the index records {@code MAIN} entry points only, so tests are the methods with a test annotation,
     * as {@code tests_for} counts them (APP4-2), and the result says only {@code MAIN} was recorded.
     */
    @Test
    void withoutTestEntryPointsAnnotatedTestMethodsAreTheTests() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        facts.at(HEAD)
                .type("x.Service", "Service.java", 1, 20)
                .method(RUN, "Service.java", 2, 8)
                .type("x.ServiceTest", "ServiceTest.java", 1, 20)
                .symbol(annotated(TEST, "ServiceTest.java", 2, "org.junit.jupiter.api.Test"))
                .symbol(annotated("x.ServiceTest#helper()", "ServiceTest.java", 8, "java.lang.Deprecated"))
                .call(TEST, RUN, "ServiceTest.java", 4)
                .call("x.ServiceTest#helper()", RUN, "ServiceTest.java", 9)
                .type("x.App", "App.java", 1, 9)
                .method("x.App#main(java.lang.String[])", "App.java", 2, 6)
                .call("x.App#main(java.lang.String[])", RUN, "App.java", 4)
                .entryPoint("x.App#main(java.lang.String[])", EntryPointKind.MAIN, "Main App");

        PathResult found = intel(facts).searchPaths(HEAD, s(RUN), 8);

        assertThat(found.paths())
                .extracting(p -> p.entryPoint().symbol(), p -> p.entryPoint().kind())
                .containsExactlyInAnyOrder(
                        tuple(s("x.App#main(java.lang.String[])"), EntryPointKind.MAIN),
                        tuple(s(TEST), EntryPointKind.TEST));
        assertThat(found.testsFromAnnotations()).isTrue();
        assertThat(found.recordedKinds()).containsExactly(EntryPointKind.MAIN);
        assertThat(found.onlyMainRecorded()).isTrue();
    }

    private static SymbolFact annotated(String id, String path, int line, String annotation) {
        String name = id.substring(id.indexOf('#') + 1, id.indexOf('('));
        return new SymbolFact(
                s(id),
                SymbolKind.METHOD,
                name,
                "void " + name + "()",
                Optional.empty(),
                new SourceLocation(RepoPath.of(path), LineRange.of(line, line + 4)),
                new NamePosition(line, 10, 10 + name.length()),
                Optional.of(s(id.substring(0, id.indexOf('#')))),
                Set.of("public"),
                List.of(annotation));
    }

    // ---------------------------------------------------------------- truncation

    /** A {@link CodeIntel} over {@code facts} that cuts every list at {@code maxResults}. */
    protected abstract CodeIntel intel(CodeFacts facts, int maxResults);

    private static final int LIMIT = 3;

    /** {@code x.Hot#hot()} has {@code callers} callers, as many callees, references and overrides. */
    private CodeIntel hot(int count) {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        InMemoryCodeFacts.CommitFacts at = facts.at(HEAD)
                .type("x.Hot", "Hot.java", 1, 200)
                .method("x.Hot#hot()", "Hot.java", 2, 4)
                .method("x.Hot#fan()", "Hot.java", 6, 20);
        for (int i = 1; i <= count; i++) {
            String caller = "x.Hot#c" + i + "()";
            String sub = "x.Hot$S" + i + "#hot()";
            at.method(caller, "Hot.java", 20 + 3 * i, 21 + 3 * i)
                    .call(caller, "x.Hot#hot()", "Hot.java", 21 + 3 * i)
                    .call("x.Hot#fan()", "x.Hot#t" + i + "()", "Hot.java", 6 + i)
                    .method(sub, "Hot.java", 100 + i, 100 + i)
                    .override(sub, "x.Hot#hot()");
        }
        return intel(facts, LIMIT);
    }

    @Test
    void listsOneOverTheLimitAreCutAndSaySo() {
        CodeIntel cut = hot(LIMIT + 1);
        SymbolId hot = s("x.Hot#hot()");

        assertThat(cut.searchCallers(HEAD, hot, 1).sites()).hasSize(LIMIT);
        assertThat(cut.searchCallers(HEAD, hot, 1).truncated()).isTrue();
        assertThat(cut.searchReferences(HEAD, hot).references()).hasSize(LIMIT);
        assertThat(cut.searchReferences(HEAD, hot).truncated()).isTrue();
        assertThat(cut.searchCallees(HEAD, s("x.Hot#fan()")).sites()).hasSize(LIMIT);
        assertThat(cut.searchCallees(HEAD, s("x.Hot#fan()")).truncated()).isTrue();
        assertThat(cut.searchOverrides(HEAD, hot).overrides()).hasSize(LIMIT);
        assertThat(cut.searchOverrides(HEAD, hot).truncated()).isTrue();
    }

    @Test
    void listsOfExactlyTheLimitAreComplete() {
        CodeIntel exact = hot(LIMIT);
        SymbolId hot = s("x.Hot#hot()");

        assertThat(exact.searchCallers(HEAD, hot, 1).sites()).hasSize(LIMIT);
        assertThat(exact.searchCallers(HEAD, hot, 1).truncated()).isFalse();
        assertThat(exact.searchReferences(HEAD, hot).references()).hasSize(LIMIT);
        assertThat(exact.searchReferences(HEAD, hot).truncated()).isFalse();
        assertThat(exact.searchCallees(HEAD, s("x.Hot#fan()")).truncated()).isFalse();
        assertThat(exact.searchOverrides(HEAD, hot).overrides()).hasSize(LIMIT);
        assertThat(exact.searchOverrides(HEAD, hot).truncated()).isFalse();
    }

    @Test
    void callersOfAnInterfaceMethodAreResolved() {
        assertThat(intel.callers(HEAD, s(SAVE), 1))
                .extracting(CallSite::caller, CallSite::confidence, CallSite::via, CallSite::depth)
                .containsExactly(tuple(s(RUN), Confidence.RESOLVED, Optional.empty(), 1));
    }

    @Test
    void callersOfAnImplementationIncludeDispatchThroughTheInterface() {
        assertThat(intel.callers(HEAD, s(SQL_SAVE), 1))
                .extracting(CallSite::caller, CallSite::confidence, CallSite::via)
                .containsExactly(tuple(s(RUN), Confidence.DISPATCH, Optional.of(s(SAVE))));
    }

    @Test
    void callersGoBreadthFirstAndStopAtEntryPoints() {
        assertThat(intel.callers(HEAD, s(SQL_SAVE), 8))
                .extracting(CallSite::caller, CallSite::depth)
                .containsExactlyInAnyOrder(tuple(s(RUN), 1), tuple(s(API), 2), tuple(s(TEST), 2));
    }

    @Test
    void callersRespectDepth() {
        assertThat(intel.callers(HEAD, s(SQL_SAVE), 1))
                .extracting(CallSite::caller)
                .containsExactly(s(RUN));
    }

    @Test
    void calleesIncludeMethodReferences() {
        assertThat(intel.callees(HEAD, s(RUN)))
                .extracting(CallSite::callee, CallSite::kind)
                .containsExactly(tuple(s(SAVE), ReferenceKind.CALL), tuple(s(HELPER), ReferenceKind.METHOD_REF));
    }

    @Test
    void overridesGoBothWays() {
        assertThat(intel.overrides(HEAD, s(SAVE)))
                .extracting(SymbolFact::id)
                .containsExactlyInAnyOrder(s(SQL_SAVE), s(MEM_SAVE));
        assertThat(intel.overrides(HEAD, s(MEM_SAVE)))
                .extracting(SymbolFact::id)
                .containsExactly(s(SAVE));
    }

    @Test
    void oneShortestPathPerEntryPoint() {
        assertThat(intel.pathsToEntryPoints(HEAD, s(MEM_SAVE), 8))
                .extracting(p -> p.entryPoint().symbol(), p -> p.steps().size())
                .containsExactlyInAnyOrder(tuple(s(API), 2), tuple(s(TEST), 2));
        EntryPath viaApi = intel.pathsToEntryPoints(HEAD, s(MEM_SAVE), 8).stream()
                .filter(p -> p.entryPoint().symbol().equals(s(API)))
                .findFirst()
                .orElseThrow();
        assertThat(viaApi.steps())
                .extracting(CallSite::caller, CallSite::callee)
                .containsExactly(tuple(s(API), s(RUN)), tuple(s(RUN), s(MEM_SAVE)));
    }

    @Test
    void noPathsBeyondMaxDepth() {
        assertThat(intel.pathsToEntryPoints(HEAD, s(MEM_SAVE), 1)).isEmpty();
    }

    @Test
    void graphDiffComparesEdges() {
        var diff = intel.graphDiff(BASE, HEAD, Optional.empty());
        assertThat(diff.added()).containsExactly(new Edge(s(RUN), s(SAVE), ReferenceKind.CALL));
        assertThat(diff.removed()).containsExactly(new Edge(s(RUN), s(SQL_SAVE), ReferenceKind.CALL));
        assertThat(intel.graphDiff(BASE, HEAD, Optional.of(s(API))).added()).isEmpty();
    }

    @Test
    void completeAnswersAreNotTruncated() {
        assertThat(intel.searchCallers(HEAD, s(SQL_SAVE), 8).truncated()).isFalse();
        assertThat(intel.searchCallers(HEAD, s(SQL_SAVE), 8).sites()).isEqualTo(intel.callers(HEAD, s(SQL_SAVE), 8));
        assertThat(intel.searchPaths(HEAD, s(MEM_SAVE), 8).truncated()).isFalse();
        assertThat(intel.searchPaths(HEAD, s(MEM_SAVE), 8).paths())
                .isEqualTo(intel.pathsToEntryPoints(HEAD, s(MEM_SAVE), 8));
        assertThat(intel.graphDiff(BASE, HEAD, Optional.empty()).complete()).isTrue();
    }

    @Test
    void aSuperCallIsNeverExpandedToOverrides() {
        // SqlStore#save calls super.save() on a base class that MemStore also extends
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        String base = "x.BaseStore#save()";
        facts.at(HEAD)
                .type("x.BaseStore", "BaseStore.java", 1, 5)
                .method(base, "BaseStore.java", 2, 4)
                .type("x.SqlStore", "SqlStore.java", 1, 5)
                .method(SQL_SAVE, "SqlStore.java", 2, 4)
                .type("x.MemStore", "MemStore.java", 1, 5)
                .method(MEM_SAVE, "MemStore.java", 2, 4)
                .override(SQL_SAVE, base)
                .override(MEM_SAVE, base)
                .superCall(SQL_SAVE, base, "SqlStore.java", 3)
                .superCall(MEM_SAVE, base, "MemStore.java", 3);
        CodeIntel withSuper = intel(facts);
        assertThat(withSuper.callers(HEAD, s(MEM_SAVE), 3)).isEmpty();
        assertThat(withSuper.callers(HEAD, s(base), 1))
                .extracting(CallSite::caller, CallSite::kind, CallSite::confidence)
                .containsExactly(
                        tuple(s(MEM_SAVE), ReferenceKind.SUPER_CALL, Confidence.RESOLVED),
                        tuple(s(SQL_SAVE), ReferenceKind.SUPER_CALL, Confidence.RESOLVED));
    }

    @Test
    void pathThroughLambdaToEntryPoint() {
        // Add a lambda that calls HELPER
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        String lambda = "x.Service#run()$lambda1";
        facts.at(HEAD)
                .type("x.Api", "Api.java", 1, 10)
                .method(API, "Api.java", 2, 5)
                .type("x.Service", "Service.java", 1, 20)
                .method(RUN, "Service.java", 2, 8)
                .method(HELPER, "Service.java", 10, 12)
                .symbol(SymbolKind.LAMBDA, lambda, "Service.java", 6, 6)
                .reference(new ReferenceFact(
                        s(RUN),
                        s(lambda),
                        ReferenceKind.CONTAINS_LAMBDA,
                        RepoPath.of("Service.java"),
                        6,
                        10,
                        6,
                        20,
                        Confidence.RESOLVED))
                .call(lambda, HELPER, "Service.java", 6)
                .call(API, RUN, "Api.java", 3)
                .entryPoint(API, EntryPointKind.GRAPHQL_QUERY, "GraphQL query handle");

        CodeIntel intelWithLambda = intel(facts);
        // Path from HELPER through lambda to API entry point
        assertThat(intelWithLambda.pathsToEntryPoints(HEAD, s(HELPER), 5))
                .extracting(p -> p.entryPoint().symbol(), p -> p.steps().size())
                .containsExactly(tuple(s(API), 2));
        EntryPath path = intelWithLambda.pathsToEntryPoints(HEAD, s(HELPER), 5).getFirst();
        assertThat(path.steps())
                .extracting(CallSite::caller, CallSite::callee)
                // From the entry point down, as EntryPath documents and oneShortestPathPerEntryPoint checks
                .containsExactly(tuple(s(API), s(RUN)), tuple(s(lambda), s(HELPER)));
    }
}
