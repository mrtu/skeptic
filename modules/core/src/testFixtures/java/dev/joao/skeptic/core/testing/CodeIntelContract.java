package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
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
import java.util.Map;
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

    // ---------------------------------------------------------------- cross-cutting (GRF-2)

    static final String SYNC = "x.Fetchers#sync(x.Fetcher)";
    static final String SYNC_LAMBDA = "x.Fetchers#sync(x.Fetcher)$lambda1";
    static final String LOG = "x.Fetchers#log()";
    static final String WIRE = "x.Wiring#wire()";
    static final String INIT = "x.Wiring#init()";
    static final String QUERY_A = "x.Resolvers#a()";
    static final String MUTATION_B = "x.Resolvers#b()";
    static final String FIELD_C = "x.Resolvers#c()";
    static final String LOAD = "x.Resolvers#load()";
    static final String REST_GET = "x.Rest#get()";
    static final String FILTER = "x.AuthFilter#doFilter()";

    /**
     * Three GraphQL fetchers wrapped by {@code sync}, one REST handler and a filter:
     *
     * <pre>
     * Wiring#init (lifecycle) ─► Wiring#wire ─► Fetchers#sync ⊃ $lambda1 ─► Fetchers#log
     * Resolvers#a (query, wrapper sync), #b (mutation, wrapper sync), #c (field, wrapper sync) ─► Resolvers#load
     * Rest#get (REST)   AuthFilter#doFilter (filter, cross-cutting)
     * </pre>
     */
    public static InMemoryCodeFacts crossCuttingFacts() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        facts.at(HEAD)
                .type("x.Fetchers", "Fetchers.java", 1, 20)
                .method(SYNC, "Fetchers.java", 2, 8)
                .symbol(SymbolKind.LAMBDA, SYNC_LAMBDA, "Fetchers.java", 4, 6)
                .method(LOG, "Fetchers.java", 10, 12)
                .reference(new ReferenceFact(
                        s(SYNC),
                        s(SYNC_LAMBDA),
                        ReferenceKind.CONTAINS_LAMBDA,
                        RepoPath.of("Fetchers.java"),
                        4,
                        10,
                        4,
                        20,
                        Confidence.RESOLVED))
                .call(SYNC_LAMBDA, LOG, "Fetchers.java", 5)
                .type("x.Wiring", "Wiring.java", 1, 20)
                .method(WIRE, "Wiring.java", 2, 8)
                .method(INIT, "Wiring.java", 10, 12)
                .call(INIT, WIRE, "Wiring.java", 11)
                .call(WIRE, SYNC, "Wiring.java", 3)
                .methodRef(WIRE, QUERY_A, "Wiring.java", 3)
                .methodRef(WIRE, MUTATION_B, "Wiring.java", 4)
                .methodRef(WIRE, FIELD_C, "Wiring.java", 5)
                .type("x.Resolvers", "Resolvers.java", 1, 20)
                .method(QUERY_A, "Resolvers.java", 2, 3)
                .method(MUTATION_B, "Resolvers.java", 4, 5)
                .method(FIELD_C, "Resolvers.java", 6, 7)
                .method(LOAD, "Resolvers.java", 8, 9)
                .call(QUERY_A, LOAD, "Resolvers.java", 3)
                .type("x.Rest", "Rest.java", 1, 5)
                .method(REST_GET, "Rest.java", 2, 4)
                .type("x.AuthFilter", "AuthFilter.java", 1, 5)
                .method(FILTER, "AuthFilter.java", 2, 4)
                .entryPoint(INIT, EntryPointKind.LIFECYCLE, "Lifecycle Wiring#init")
                .entryPoint(wrapped(QUERY_A, EntryPointKind.GRAPHQL_QUERY, "GraphQL query a"))
                .entryPoint(wrapped(MUTATION_B, EntryPointKind.GRAPHQL_MUTATION, "GraphQL mutation b"))
                .entryPoint(wrapped(FIELD_C, EntryPointKind.GRAPHQL_FIELD, "GraphQL field T.c"))
                .entryPoint(REST_GET, EntryPointKind.REST, "GET /api/x")
                .entryPoint(new EntryPointFact(
                        s(FILTER),
                        EntryPointKind.SERVLET_FILTER,
                        "Filter AuthFilter",
                        true,
                        Map.of("class", "x.AuthFilter")));
        return facts;
    }

    private static EntryPointFact wrapped(String symbol, EntryPointKind kind, String displayName) {
        return new EntryPointFact(s(symbol), kind, displayName, false, Map.of("wrapper", SYNC));
    }

    /** What a {@link CodeIntel} over {@link #crossCuttingFacts()} answers at {@link #HEAD}, by the rules of GRF-2. */
    public static void assertCrossCutting(CodeIntel intel) {
        // A wrapper counts the fetchers naming it and traces none of them
        PathResult sync = intel.searchPaths(HEAD, s(SYNC), 8);
        assertThat(sync.paths()).isEmpty();
        assertThat(sync.crossCutting()).hasValueSatisfying(c -> {
            assertThat(c.symbol()).isEqualTo(s(SYNC));
            assertThat(c.kind()).isEqualTo(CrossCutting.Kind.GRAPHQL_WRAPPER);
            assertThat(c.wraps()).isEqualTo(3);
            assertThat(c.wrappedKinds())
                    .containsExactlyInAnyOrder(
                            EntryPointKind.GRAPHQL_QUERY,
                            EntryPointKind.GRAPHQL_MUTATION,
                            EntryPointKind.GRAPHQL_FIELD);
            assertThat(c.sample())
                    .extracting(e -> e.symbol())
                    .containsExactlyInAnyOrder(s(QUERY_A), s(MUTATION_B), s(FIELD_C));
        });
        // A helper called only from inside the wrapper's lambda stops at the wrapper, never reaching Wiring#init
        PathResult log = intel.searchPaths(HEAD, s(LOG), 8);
        assertThat(log.paths()).extracting(p -> p.entryPoint().symbol()).doesNotContain(s(INIT));
        assertThat(log.crossCutting()).map(CrossCutting::symbol).contains(s(SYNC));
        // Callers of the wrapper are listed as for any symbol, marked
        CallerResult callers = intel.searchCallers(HEAD, s(SYNC), 3);
        assertThat(callers.sites()).extracting(CallSite::caller).contains(s(WIRE));
        assertThat(callers.crossCutting()).map(CrossCutting::wraps).contains(3);
        // A filter applies to every REST and GraphQL entry point
        PathResult filter = intel.searchPaths(HEAD, s(FILTER), 8);
        assertThat(filter.paths()).isEmpty();
        assertThat(filter.crossCutting()).hasValueSatisfying(c -> {
            assertThat(c.kind()).isEqualTo(CrossCutting.Kind.SERVLET_FILTER);
            assertThat(c.wraps()).isEqualTo(4);
            assertThat(c.note()).contains("every matching request");
        });
        // An ordinary resolver's helper keeps its traced path and has no marker
        PathResult load = intel.searchPaths(HEAD, s(LOAD), 8);
        assertThat(load.paths()).extracting(p -> p.entryPoint().symbol()).containsExactly(s(QUERY_A));
        assertThat(load.crossCutting()).isEmpty();
        assertThat(intel.searchCallers(HEAD, s(LOAD), 3).crossCutting()).isEmpty();
    }

    /** A {@link StubCodeIntel} canned with the answers {@link #assertCrossCutting} expects. */
    public static StubCodeIntel crossCuttingStub() {
        Set<EntryPointKind> graphQl =
                Set.of(EntryPointKind.GRAPHQL_QUERY, EntryPointKind.GRAPHQL_MUTATION, EntryPointKind.GRAPHQL_FIELD);
        List<EntryPointFact> fetchers = List.of(
                wrapped(QUERY_A, EntryPointKind.GRAPHQL_QUERY, "GraphQL query a"),
                wrapped(MUTATION_B, EntryPointKind.GRAPHQL_MUTATION, "GraphQL mutation b"),
                wrapped(FIELD_C, EntryPointKind.GRAPHQL_FIELD, "GraphQL field T.c"));
        CrossCutting sync =
                new CrossCutting(s(SYNC), CrossCutting.Kind.GRAPHQL_WRAPPER, 3, graphQl, fetchers, "Wraps 3 fetchers.");
        CrossCutting filter = new CrossCutting(
                s(FILTER),
                CrossCutting.Kind.SERVLET_FILTER,
                4,
                Set.of(EntryPointKind.REST, EntryPointKind.GRAPHQL_QUERY),
                fetchers,
                "It runs on every matching request.");
        EntryPointFact queryA = fetchers.getFirst();
        CallSite load = new CallSite(
                s(QUERY_A),
                s(LOAD),
                RepoPath.of("Resolvers.java"),
                3,
                ReferenceKind.CALL,
                Confidence.RESOLVED,
                Optional.empty(),
                1);
        CallSite wire = new CallSite(
                s(WIRE),
                s(SYNC),
                RepoPath.of("Wiring.java"),
                3,
                ReferenceKind.CALL,
                Confidence.RESOLVED,
                Optional.empty(),
                1);
        return new StubCodeIntel()
                .crossCutting(s(SYNC), sync)
                .crossCutting(s(FILTER), filter)
                .callers(s(SYNC), List.of(wire))
                .paths(
                        s(LOG),
                        new PathResult(List.of(), false, Set.of(EntryPointKind.values()), false, Optional.of(sync)))
                .paths(s(LOAD), List.of(new EntryPath(queryA, List.of(load))))
                .callers(s(LOAD), List.of(load));
    }

    @Test
    void crossCuttingSymbolsAreCountedNotTraced() {
        assertCrossCutting(intel(crossCuttingFacts()));
    }

    /** The stub other modules test against answers the same shape (GRF-2). */
    @Test
    void theStubAnswersCrossCuttingAsTheContractSays() {
        assertCrossCutting(crossCuttingStub());
    }
}
