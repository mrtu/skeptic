package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Cross-cutting symbols (DESIGN §6.4, §9.5): GraphQL wrappers named by the fetchers' {@code detail.wrapper} (IDX-2),
 * filters and error handlers marked {@code crossCutting}, and the lambdas and anonymous classes inside them.
 *
 * <pre>
 * Wiring#init (lifecycle) ─► Wiring#wire ─► Fetchers#sync ⊃ $lambda1 ─► Fetchers#log
 *                                        └► Fetchers#async ⊃ new Fetchers$1, Fetchers$1#run ─► Fetchers#trace
 * Resolvers#q0..q11 (query, wrapper sync), Resolvers#m (mutation, wrapper async) ─► Resolvers#load ─► Store#get
 * Rest#get (REST) ─► Store#get    AuthFilter#doFilter (filter)    Advice#handle (error handler)
 * </pre>
 */
class CrossCuttingTest {
    static final String SYNC = "x.Fetchers#sync(x.Fetcher)";
    static final String SYNC_LAMBDA = "x.Fetchers#sync(x.Fetcher)$lambda1";
    static final String ASYNC = "x.Fetchers#async(x.Fetcher)";
    static final String ANON = "x.Fetchers$1";
    static final String ANON_RUN = "x.Fetchers$1#run()";
    static final String LOG = "x.Fetchers#log()";
    static final String TRACE = "x.Fetchers#trace()";
    static final String WIRE = "x.Wiring#wire()";
    static final String INIT = "x.Wiring#init()";
    static final String MUTATION = "x.Resolvers#m()";
    static final String LOAD = "x.Resolvers#load()";
    static final String STORE_GET = "x.Store#get()";
    static final String REST_GET = "x.Rest#get()";
    static final String FILTER = "x.AuthFilter#doFilter()";
    static final String HANDLER = "x.Advice#handle()";
    static final int QUERIES = 12;

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);
    GraphCodeIntel intel = new GraphCodeIntel(facts);

    static String query(int i) {
        return "x.Resolvers#q" + i + "()";
    }

    @BeforeEach
    void graph() {
        at.type("x.Fetchers", "Fetchers.java", 1, 40)
                .method(SYNC, "Fetchers.java", 2, 8)
                .symbol(SymbolKind.LAMBDA, SYNC_LAMBDA, "Fetchers.java", 4, 6)
                .method(ASYNC, "Fetchers.java", 10, 18)
                .symbol(SymbolKind.ANONYMOUS_CLASS, ANON, "Fetchers.java", 12, 16)
                .method(ANON_RUN, "Fetchers.java", 13, 15)
                .method(LOG, "Fetchers.java", 20, 22)
                .method(TRACE, "Fetchers.java", 24, 26)
                .reference(ref(
                        SYNC, SYNC_LAMBDA, ReferenceKind.CONTAINS_LAMBDA, "Fetchers.java", 4, 10, Confidence.RESOLVED))
                .call(SYNC_LAMBDA, LOG, "Fetchers.java", 5)
                .reference(ref(ASYNC, ANON, ReferenceKind.CONTAINS_CLASS, "Fetchers.java", 12))
                .call(ANON_RUN, TRACE, "Fetchers.java", 14)
                .type("x.Wiring", "Wiring.java", 1, 40)
                .method(WIRE, "Wiring.java", 2, 30)
                .method(INIT, "Wiring.java", 32, 34)
                .call(INIT, WIRE, "Wiring.java", 33)
                .call(WIRE, SYNC, "Wiring.java", 3)
                .call(WIRE, ASYNC, "Wiring.java", 4)
                .type("x.Resolvers", "Resolvers.java", 1, 80)
                .method(MUTATION, "Resolvers.java", 2, 3)
                .method(LOAD, "Resolvers.java", 4, 5)
                .call(MUTATION, LOAD, "Resolvers.java", 3)
                .call(LOAD, STORE_GET, "Resolvers.java", 5)
                .entryPoint(wrapped(MUTATION, EntryPointKind.GRAPHQL_MUTATION, "GraphQL mutation m", ASYNC))
                .type("x.Store", "Store.java", 1, 5)
                .method(STORE_GET, "Store.java", 2, 4)
                .type("x.Rest", "Rest.java", 1, 5)
                .method(REST_GET, "Rest.java", 2, 4)
                .call(REST_GET, STORE_GET, "Rest.java", 3)
                .entryPoint(REST_GET, EntryPointKind.REST, "GET /api/x")
                .type("x.AuthFilter", "AuthFilter.java", 1, 5)
                .method(FILTER, "AuthFilter.java", 2, 4)
                .entryPoint(new EntryPointFact(
                        s(FILTER),
                        EntryPointKind.SERVLET_FILTER,
                        "Filter AuthFilter",
                        true,
                        Map.of("class", "x.AuthFilter")))
                .type("x.Advice", "Advice.java", 1, 5)
                .method(HANDLER, "Advice.java", 2, 4)
                .entryPoint(new EntryPointFact(
                        s(HANDLER),
                        EntryPointKind.ERROR_HANDLER,
                        "Error handler Advice#handle",
                        true,
                        Map.of("class", "x.Advice", "exception", "java.lang.Exception")))
                .entryPoint(INIT, EntryPointKind.LIFECYCLE, "Lifecycle Wiring#init");
        for (int i = 0; i < QUERIES; i++) {
            at.method(query(i), "Resolvers.java", 10 + 2 * i, 11 + 2 * i)
                    .methodRef(WIRE, query(i), "Wiring.java", 5 + i)
                    .entryPoint(wrapped(query(i), EntryPointKind.GRAPHQL_QUERY, "GraphQL query q" + i, SYNC));
        }
        at.call(query(0), LOAD, "Resolvers.java", 11);
    }

    static EntryPointFact wrapped(String symbol, EntryPointKind kind, String displayName, String wrapper) {
        return new EntryPointFact(
                s(symbol), kind, displayName, false, Map.of("type", "Query", "field", displayName, "wrapper", wrapper));
    }

    @Test
    void aChangedWrapperCountsTheFetchersItWrapsAndTracesNone() {
        PathResult found = intel.searchPaths(C, s(SYNC), 8);

        assertThat(found.paths()).isEmpty();
        assertThat(found.truncated()).isFalse();
        CrossCutting sync = found.crossCutting().orElseThrow();
        assertThat(sync.symbol()).isEqualTo(s(SYNC));
        assertThat(sync.kind()).isEqualTo(CrossCutting.Kind.GRAPHQL_WRAPPER);
        assertThat(sync.wraps()).isEqualTo(QUERIES);
        assertThat(sync.wrappedKinds()).containsExactly(EntryPointKind.GRAPHQL_QUERY);
        assertThat(sync.sample())
                .hasSize(CrossCutting.SAMPLE)
                .extracting(EntryPointFact::displayName)
                .isSorted()
                .startsWith("GraphQL query q0", "GraphQL query q1", "GraphQL query q10");
        assertThat(sync.note()).contains("(" + QUERIES + ")").contains("not traced");
    }

    @Test
    void eachWrapperCountsOnlyTheFetchersNamingIt() {
        CrossCutting async = intel.searchPaths(C, s(ASYNC), 8).crossCutting().orElseThrow();

        assertThat(async.wraps()).isEqualTo(1);
        assertThat(async.wrappedKinds()).containsExactly(EntryPointKind.GRAPHQL_MUTATION);
        assertThat(async.sample()).extracting(EntryPointFact::symbol).containsExactly(s(MUTATION));
    }

    @Test
    void aHelperCalledOnlyFromInsideTheWrappersLambdaStopsAtTheWrapper() {
        PathResult found = intel.searchPaths(C, s(LOG), 8);

        // Without the stop the climb goes on through sync and the wiring to Wiring#init
        assertThat(found.paths()).isEmpty();
        assertThat(found.crossCutting()).map(CrossCutting::symbol).contains(s(SYNC));
        assertThat(found.crossCutting()).map(CrossCutting::wraps).contains(QUERIES);
    }

    @Test
    void aHelperInsideAnAnonymousClassOfAWrapperStopsAtTheWrapper() {
        PathResult found = intel.searchPaths(C, s(TRACE), 8);

        assertThat(found.paths()).isEmpty();
        assertThat(found.crossCutting()).map(CrossCutting::symbol).contains(s(ASYNC));
    }

    @Test
    void aLambdaInsideAWrapperIsCrossCuttingItself() {
        assertThat(intel.searchPaths(C, s(SYNC_LAMBDA), 8).crossCutting())
                .map(CrossCutting::symbol)
                .contains(s(SYNC));
        assertThat(intel.searchPaths(C, s(ANON_RUN), 8).crossCutting())
                .map(CrossCutting::symbol)
                .contains(s(ASYNC));
        assertThat(intel.searchPaths(C, s(SYNC_LAMBDA), 8).paths()).isEmpty();
    }

    @Test
    void aChangedFilterAndAChangedErrorHandlerReportEveryMatchingRequest() {
        // Twelve queries, the mutation and the REST handler: the filters and the lifecycle method are not requests
        int requests = QUERIES + 2;
        CrossCutting filter = intel.searchPaths(C, s(FILTER), 8).crossCutting().orElseThrow();
        CrossCutting handler =
                intel.searchPaths(C, s(HANDLER), 8).crossCutting().orElseThrow();

        assertThat(filter.kind()).isEqualTo(CrossCutting.Kind.SERVLET_FILTER);
        assertThat(handler.kind()).isEqualTo(CrossCutting.Kind.ERROR_HANDLER);
        for (CrossCutting marker : new CrossCutting[] {filter, handler}) {
            assertThat(marker.wraps()).isEqualTo(requests);
            assertThat(marker.wrappedKinds())
                    .containsExactlyInAnyOrder(
                            EntryPointKind.GRAPHQL_QUERY, EntryPointKind.GRAPHQL_MUTATION, EntryPointKind.REST);
            assertThat(marker.note()).contains("every matching request").contains("(" + requests + ")");
            assertThat(marker.sample()).hasSize(CrossCutting.SAMPLE);
        }
        // A filter is an entry point, but its own search traces nothing
        assertThat(intel.searchPaths(C, s(FILTER), 8).paths()).isEmpty();
    }

    @Test
    void anOrdinaryResolverChangeStillGetsItsTracedPath() {
        PathResult load = intel.searchPaths(C, s(LOAD), 8);

        assertThat(load.paths())
                .extracting(p -> p.entryPoint().symbol(), p -> p.steps().size())
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(s(query(0)), 1),
                        org.assertj.core.groups.Tuple.tuple(s(MUTATION), 1));
        assertThat(load.crossCutting()).isEmpty();
        PathResult resolver = intel.searchPaths(C, s(query(3)), 8);
        assertThat(resolver.paths()).extracting(EntryPath::steps).contains(java.util.List.of());
        assertThat(resolver.crossCutting()).isEmpty();
    }

    @Test
    void aSymbolThatIsNotCrossCuttingHasNoMarker() {
        assertThat(intel.searchPaths(C, s(STORE_GET), 8).crossCutting()).isEmpty();
        assertThat(intel.searchPaths(C, s(STORE_GET), 8).paths()).hasSize(3);
        assertThat(intel.searchCallers(C, s(STORE_GET), 8).crossCutting()).isEmpty();
        assertThat(intel.searchCallers(C, s(WIRE), 8).crossCutting()).isEmpty();
    }

    @Test
    void callersOfAWrapperAreListedAsNowAndMarked() {
        CallerResult callers = intel.searchCallers(C, s(SYNC), 3);

        assertThat(callers.sites()).extracting(CallSite::caller).containsExactly(s(WIRE), s(INIT));
        assertThat(callers.crossCutting()).map(CrossCutting::wraps).contains(QUERIES);
        assertThat(intel.searchCallers(C, s(SYNC_LAMBDA), 3).crossCutting())
                .map(CrossCutting::symbol)
                .contains(s(SYNC));
        assertThat(intel.searchCallers(C, s(FILTER), 3).crossCutting())
                .map(CrossCutting::kind)
                .contains(CrossCutting.Kind.SERVLET_FILTER);
    }

    @Test
    void callersOfAHelperInsideAWrapperStillClimbThroughIt() {
        // Only path searches stop at a cross-cutting symbol: callers list the wiring as for any symbol
        assertThat(intel.searchCallers(C, s(LOG), 8).sites())
                .extracting(CallSite::caller)
                .contains(s(SYNC), s(WIRE), s(INIT));
        assertThat(intel.searchCallers(C, s(LOG), 8).crossCutting()).isEmpty();
    }

    @Test
    void aWrapperDetailThatIsNotAnIdIsIgnored() {
        at.entryPoint(new EntryPointFact(
                s(REST_GET), EntryPointKind.REST, "GET /api/y", false, Map.of("wrapper", "not an id")));
        at.entryPoint(
                new EntryPointFact(s(REST_GET), EntryPointKind.REST, "GET /api/z", false, Map.of("wrapper", " ")));

        assertThat(intel.searchPaths(C, s(STORE_GET), 8).crossCutting()).isEmpty();
        assertThat(intel.searchPaths(C, s(SYNC), 8).crossCutting().orElseThrow().wraps())
                .isEqualTo(QUERIES);
    }

    @Test
    void theMarkersFollowANewIndexRunOfTheCommit() {
        assertThat(intel.searchPaths(C, s(SYNC), 8).crossCutting().orElseThrow().wraps())
                .isEqualTo(QUERIES);

        at.method(query(QUERIES), "Resolvers.java", 70, 71)
                .entryPoint(wrapped(query(QUERIES), EntryPointKind.GRAPHQL_QUERY, "GraphQL query qn", SYNC));

        assertThat(intel.searchPaths(C, s(SYNC), 8).crossCutting().orElseThrow().wraps())
                .isEqualTo(QUERIES + 1);
    }

    @Test
    void theMarkersAreReadOncePerCommitBesideItsEntryPoints() {
        CountingCodeFacts counted = new CountingCodeFacts(facts);
        GraphCodeIntel over = new GraphCodeIntel(counted);

        over.searchPaths(C, s(SYNC), 8);
        int first = counted.calls("referencesFrom");
        over.searchPaths(C, s(ASYNC), 8);
        over.searchCallers(C, s(SYNC), 3);

        // sync, its lambda, async, its anonymous class's run(), the filter and the handler
        assertThat(first).isEqualTo(6);
        assertThat(counted.calls("referencesFrom")).isEqualTo(first);
        assertThat(counted.calls("entryPoints")).isEqualTo(1);
    }

    @Test
    void aCommitWithoutWrappersOrMarkedEntryPointsHasNoMarkers() {
        InMemoryCodeFacts plain = new InMemoryCodeFacts();
        plain.at(C)
                .type("x.A", "A.java", 1, 9)
                .method("x.A#a()", "A.java", 2, 4)
                .method("x.A#b()", "A.java", 5, 7)
                .call("x.A#a()", "x.A#b()", "A.java", 3)
                .entryPoint("x.A#a()", EntryPointKind.MAIN, "Main A");
        GraphCodeIntel over = new GraphCodeIntel(plain);

        assertThat(over.searchPaths(C, s("x.A#b()"), 8).crossCutting()).isEmpty();
        assertThat(over.searchPaths(C, s("x.A#b()"), 8).paths()).hasSize(1);
    }
}
