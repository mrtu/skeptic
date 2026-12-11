package dev.joao.skeptic.graph;

import static dev.joao.skeptic.graph.Facts.C;
import static dev.joao.skeptic.graph.Facts.ref;
import static dev.joao.skeptic.graph.Facts.s;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.graph.GraphDocument.Edge;
import dev.joao.skeptic.graph.GraphDocument.Resolution;
import dev.joao.skeptic.graph.GraphDocument.Symbol;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The graph export and the id map (GRF-3), against the overlay builder's own schemas ({@code skeptic-graph.v1.json},
 * {@code skeptic-ids.v1.json}, copied from {@code repo-overlays} branch {@code skeptic-format-v1}).
 *
 * <pre>
 * src/main/java/a/Api.java      a.Api: NAME, Api(), handle() (REST) ─► Port#go ⇒ Service#go, ?#mystery(2), super.go()
 *                               find(int), find(String), Inner#run() ⊃ $lambda1, new Api$1 { get() }
 * src/main/java/a/Port.java     a.Port#go()           src/main/java/a/Service.java  a.Service#go() overrides Port#go
 * src/main/java/a/Wiring.java   wire() ─► b.Wrap#sync(b.Fetcher) (this::resolve), resolve() (GraphQL, wrapper sync)
 * src/main/java/ab/Other.java   ab.Other#x()          src/test/java/a/ApiTest.java  test() (TEST) ─► handle()
 * </pre>
 */
class GraphExportTest {
    static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");
    static final String BY = "Skeptic test";

    static final String API_PATH = "src/main/java/a/Api.java";
    static final String WIRING_PATH = "src/main/java/a/Wiring.java";
    static final String TEST_PATH = "src/test/java/a/ApiTest.java";
    static final String HANDLE = "a.Api#handle()";
    static final String PORT_GO = "a.Port#go()";
    static final String SERVICE_GO = "a.Service#go()";
    static final String FIND_INT = "a.Api#find(int)";
    static final String FIND_STRING = "a.Api#find(java.lang.String)";
    static final String CTOR = "a.Api#Api()";
    static final String RUN = "a.Api$Inner#run()";
    static final String LAMBDA = "a.Api$Inner#run()$lambda1";
    static final String ANON = "a.Api$1";
    static final String ANON_GET = "a.Api$1#get()";
    static final String WIRE = "a.Wiring#wire()";
    static final String RESOLVE = "a.Wiring#resolve()";
    static final String SYNC = "b.Wrap#sync(b.Fetcher)";
    static final String TEST = "a.ApiTest#test()";

    static final JsonMapper JSON = JsonMapper.builder().build();

    InMemoryCodeFacts facts = new InMemoryCodeFacts();
    InMemoryCodeFacts.CommitFacts at = facts.at(C);

    @BeforeEach
    void index() {
        at.type("a.Api", API_PATH, 1, 40)
                .symbol(SymbolKind.FIELD, "a.Api#NAME", API_PATH, 2, 2)
                .symbol(SymbolKind.CONSTRUCTOR, CTOR, API_PATH, 3, 3)
                .method(HANDLE, API_PATH, 4, 9)
                .method(FIND_INT, API_PATH, 10, 12)
                .method(FIND_STRING, API_PATH, 13, 15)
                .symbol(SymbolKind.CLASS, "a.Api$Inner", API_PATH, 16, 30)
                .method(RUN, API_PATH, 17, 25)
                .symbol(SymbolKind.LAMBDA, LAMBDA, API_PATH, 18, 18)
                .symbol(SymbolKind.ANONYMOUS_CLASS, ANON, API_PATH, 19, 24)
                .method(ANON_GET, API_PATH, 20, 23)
                .iface("a.Port", "src/main/java/a/Port.java", 1, 3)
                .method(PORT_GO, "src/main/java/a/Port.java", 2, 2)
                .type("a.Service", "src/main/java/a/Service.java", 1, 5)
                .method(SERVICE_GO, "src/main/java/a/Service.java", 2, 4)
                .override(SERVICE_GO, PORT_GO)
                .override(SERVICE_GO, "java.lang.Object#go()")
                .type("a.Wiring", WIRING_PATH, 1, 20)
                .method(WIRE, WIRING_PATH, 2, 10)
                .method(RESOLVE, WIRING_PATH, 11, 13)
                .type("ab.Other", "src/main/java/ab/Other.java", 1, 3)
                .method("ab.Other#x()", "src/main/java/ab/Other.java", 2, 2)
                .type("a.ApiTest", TEST_PATH, 1, 5)
                .method(TEST, TEST_PATH, 2, 4)
                .call(HANDLE, PORT_GO, API_PATH, 5)
                .reference(ref(HANDLE, "?#mystery(2)", ReferenceKind.CALL, API_PATH, 6, 1, Confidence.NAME))
                .superCall(HANDLE, PORT_GO, API_PATH, 7)
                .call(HANDLE, "java.util.List#size()", API_PATH, 8)
                .reference(ref(RUN, LAMBDA, ReferenceKind.CONTAINS_LAMBDA, API_PATH, 18))
                .reference(ref(RUN, ANON, ReferenceKind.CONTAINS_CLASS, API_PATH, 19))
                .reference(ref(WIRE, "b.Wrap", ReferenceKind.TYPE_USE, WIRING_PATH, 3))
                .call(WIRE, SYNC, WIRING_PATH, 5)
                .methodRef(WIRE, RESOLVE, WIRING_PATH, 6)
                .methodRef(WIRE, RESOLVE, WIRING_PATH, 9)
                .call(TEST, HANDLE, TEST_PATH, 3)
                .entryPoint(HANDLE, EntryPointKind.REST, "GET /api/a")
                .entryPoint(new EntryPointFact(
                        s(RESOLVE),
                        EntryPointKind.GRAPHQL_QUERY,
                        "GraphQL query resolve",
                        false,
                        Map.of("type", "Query", "field", "resolve", "wrapper", SYNC, "at", WIRING_PATH + ":4")))
                .entryPoint(TEST, EntryPointKind.TEST, "Test ApiTest#test");
    }

    GraphDocument graph(String scope) {
        return GraphExport.graph(facts, C, ExportScope.parse(scope), AT, BY);
    }

    IdsDocument ids(String scope) {
        return GraphExport.ids(facts, C, ExportScope.parse(scope), AT);
    }

    static byte[] json(GraphDocument doc) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GraphExport.write(doc, out);
        return out.toByteArray();
    }

    static byte[] json(IdsDocument doc) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GraphExport.write(doc, out);
        return out.toByteArray();
    }

    static List<Error> validate(String schemaResource, byte[] document) {
        try (InputStream schemaText = GraphExportTest.class.getResourceAsStream("/" + schemaResource)) {
            assertThat(schemaText).as(schemaResource).isNotNull();
            Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(schemaText);
            return schema.validate(JSON.readTree(document));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Optional<Symbol> symbol(GraphDocument doc, String id) {
        return doc.symbols().stream().filter(x -> x.id().value().equals(id)).findFirst();
    }

    static List<Edge> edgesFrom(GraphDocument doc, String from) {
        return doc.edges().stream().filter(e -> e.from().value().equals(from)).toList();
    }

    @Test
    void theGraphExportValidatesAgainstTheBuildersSchema() {
        byte[] whole = json(graph(""));
        byte[] scoped = json(graph("src/main/java/a"));

        assertThat(validate("skeptic-graph.v1.json", whole)).isEmpty();
        assertThat(validate("skeptic-graph.v1.json", scoped)).isEmpty();
    }

    @Test
    void theIdMapValidatesAgainstTheBuildersSchema() {
        assertThat(validate("skeptic-ids.v1.json", json(ids("")))).isEmpty();
        assertThat(validate("skeptic-ids.v1.json", json(ids("src/main/java/a"))))
                .isEmpty();
    }

    @Test
    void theSchemaCheckCatchesADocumentOutsideTheFormat() {
        byte[] wrong = new String(json(graph("")), StandardCharsets.UTF_8)
                .replace("\"resolution\":\"resolved\"", "\"resolution\":\"bound\"")
                .getBytes(StandardCharsets.UTF_8);

        assertThat(validate("skeptic-graph.v1.json", wrong)).isNotEmpty();
    }

    @Test
    void theHeaderNamesTheFormatTheCommitAndTheScope() {
        JsonNode root = JSON.readTree(json(graph("./src/main/java/a/")));

        assertThat(root.path("format").asString()).isEqualTo("skeptic-graph");
        assertThat(root.path("version").asInt()).isEqualTo(1);
        assertThat(root.path("commit").asString()).isEqualTo(C.hex());
        assertThat(root.path("scope").asString()).isEqualTo("src/main/java/a");
        assertThat(root.path("generatedAt").asString()).isEqualTo("2026-12-11T10:00:00Z");
        assertThat(root.path("generatedBy").asString()).isEqualTo(BY);
        assertThat(root.has("skipped")).isFalse();
        assertThat(JSON.readTree(json(ids(""))).path("format").asString()).isEqualTo("skeptic-ids");
    }

    @Test
    void aGraphExportRoundTrips() {
        GraphDocument doc = graph("");

        GraphDocument read = GraphExport.readGraph(new ByteArrayInputStream(json(doc)));

        assertThat(read).isEqualTo(doc);
        assertThat(json(read)).isEqualTo(json(doc));
    }

    @Test
    void anIdMapRoundTrips() {
        IdsDocument doc = ids("");

        IdsDocument read = GraphExport.readIds(new ByteArrayInputStream(json(doc)));

        assertThat(read).isEqualTo(doc);
    }

    @Test
    void aDocumentOfAnotherFormatOrVersionIsRefused() {
        byte[] ids = json(ids(""));
        byte[] v2 = new String(json(graph("")), StandardCharsets.UTF_8)
                .replace("\"version\":1", "\"version\":2")
                .getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> GraphExport.readGraph(new ByteArrayInputStream(ids)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GraphExport.readGraph(new ByteArrayInputStream(v2)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GraphExport.readIds(new ByteArrayInputStream(json(graph("")))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overloadsAreListedTogetherNeverCollapsed() {
        IdsDocument doc = ids("");

        assertThat(doc.entries())
                .filteredOn(e -> e.name().equals("Api.find"))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.file()).isEqualTo(RepoPath.of(API_PATH));
                    assertThat(e.kind()).isEqualTo(SymbolKind.METHOD);
                    assertThat(e.ids()).containsExactly(s(FIND_INT), s(FIND_STRING));
                });
        Symbol findInt = symbol(graph(""), FIND_INT).orElseThrow();
        Symbol findString = symbol(graph(""), FIND_STRING).orElseThrow();
        assertThat(findInt.parameterCount()).contains(1);
        assertThat(findString.parameterCount()).contains(1);
    }

    @Test
    void idMapNamesAreTheOverlaysForm() {
        Map<String, List<SymbolId>> byName = ids("").entries().stream()
                .collect(java.util.stream.Collectors.toMap(
                        e -> e.name() + " " + e.kind(), IdsDocument.Entry::ids, (a, b) -> a));

        assertThat(byName)
                .containsEntry("Api CLASS", List.of(s("a.Api")))
                .containsEntry("Api.NAME FIELD", List.of(s("a.Api#NAME")))
                .containsEntry("Api.Api CONSTRUCTOR", List.of(s(CTOR)))
                .containsEntry("Api.handle METHOD", List.of(s(HANDLE)))
                .containsEntry("Api.Inner CLASS", List.of(s("a.Api$Inner")))
                .containsEntry("Api.Inner.run METHOD", List.of(s(RUN)))
                .containsEntry("Port INTERFACE", List.of(s("a.Port")));
        // Lambdas, anonymous classes and their members are not listed: no overlay entry can name them
        assertThat(ids("").entries())
                .flatExtracting(IdsDocument.Entry::ids)
                .doesNotContain(s(LAMBDA), s(ANON), s(ANON_GET));
    }

    @Test
    void oneNameInOneFileWithTwoKindsHasOneRowPerKind() {
        at.symbol(SymbolKind.FIELD, "a.Api#handle", API_PATH, 2, 2);

        assertThat(ids("").entries())
                .filteredOn(e -> e.name().equals("Api.handle"))
                .extracting(IdsDocument.Entry::kind)
                .containsExactly(SymbolKind.METHOD, SymbolKind.FIELD);
    }

    @Test
    void aScopeKeepsSymbolsEdgesAndEntryPointsDeclaredUnderIt() {
        GraphDocument doc = graph("src/main/java/a");

        assertThat(doc.symbols())
                .extracting(x -> x.file().value())
                .allMatch(f -> f.startsWith("src/main/java/a/"))
                .contains(API_PATH, WIRING_PATH);
        assertThat(doc.edges()).extracting(e -> e.from().value()).doesNotContain(TEST);
        assertThat(doc.entryPoints()).extracting(e -> e.symbol().value()).containsExactlyInAnyOrder(HANDLE, RESOLVE);
        // Targets may lie outside the scope
        assertThat(edgesFrom(doc, WIRE)).extracting(e -> e.to().value()).contains(SYNC, "b.Wrap");
        assertThat(ids("src/main/java/a").entries())
                .extracting(e -> e.file().value())
                .allMatch(f -> f.startsWith("src/main/java/a/"));
    }

    @Test
    void aScopeIsAPathPrefixByWholeSegments() {
        assertThat(graph("src/main/java/a").symbols())
                .extracting(x -> x.id().value())
                .doesNotContain("ab.Other");
        assertThat(graph("src/main/java/ab").symbols())
                .extracting(x -> x.id().value())
                .containsExactly("ab.Other", "ab.Other#x()");
        assertThat(graph(API_PATH).symbols()).extracting(x -> x.file().value()).containsOnly(API_PATH);
        assertThat(graph("").symbols()).hasSize(graph(".").symbols().size()).hasSize(22);
        assertThat(graph("src/nothing").symbols()).isEmpty();
        assertThat(graph("src/nothing").edges()).isEmpty();
    }

    @Test
    void aScopeOutsideTheRepositoryIsRefused() {
        assertThatThrownBy(() -> ExportScope.parse("/etc")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExportScope.parse("src/../..")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExportScope.parse("src//a")).isInstanceOf(IllegalArgumentException.class);
        assertThat(ExportScope.parse("./src/a/").path()).isEqualTo("src/a");
        assertThat(ExportScope.parse(".")).isEqualTo(ExportScope.WHOLE);
        assertThat(ExportScope.parse("")).isEqualTo(ExportScope.WHOLE);
    }

    @Test
    void symbolsCarryKindFileLinesEnclosingOverridesAndModifiers() {
        GraphDocument doc = graph("");

        assertThat(symbol(doc, SERVICE_GO).orElseThrow()).satisfies(x -> {
            assertThat(x.kind()).isEqualTo(SymbolKind.METHOD);
            assertThat(x.file()).isEqualTo(RepoPath.of("src/main/java/a/Service.java"));
            assertThat(x.lines()).isEqualTo(LineRange.of(2, 4));
            assertThat(x.enclosing()).contains(s("a.Service"));
            assertThat(x.overrides()).containsExactly(s(PORT_GO), s("java.lang.Object#go()"));
            assertThat(x.parameterCount()).contains(0);
            assertThat(x.modifiers()).containsExactly("public");
        });
        assertThat(symbol(doc, CTOR).orElseThrow()).satisfies(x -> {
            assertThat(x.kind()).isEqualTo(SymbolKind.CONSTRUCTOR);
            assertThat(x.name()).isEqualTo("<init>");
            assertThat(x.parameterCount()).contains(0);
            assertThat(x.overrides()).isEmpty();
        });
        assertThat(symbol(doc, LAMBDA).orElseThrow().enclosing()).contains(s(RUN));
        assertThat(symbol(doc, ANON_GET).orElseThrow().enclosing()).contains(s(ANON));
        assertThat(symbol(doc, "a.Api").orElseThrow().enclosing()).isEmpty();
        assertThat(symbol(doc, "a.Api").orElseThrow().parameterCount()).isEmpty();
        assertThat(symbol(doc, "a.Api#NAME").orElseThrow().parameterCount()).isEmpty();
        assertThat(symbol(doc, LAMBDA).orElseThrow().parameterCount()).isEmpty();
    }

    @Test
    void symbolsAreInFileAndLineOrder() {
        List<Symbol> symbols = graph(API_PATH).symbols();

        assertThat(symbols).extracting(x -> x.lines().start()).isSorted();
        assertThat(symbols.getFirst().id()).isEqualTo(s("a.Api"));
    }

    @Test
    void aCallThroughAnOverriddenMethodIsExpandedToItsOverridesWithVia() {
        List<Edge> fromHandle = edgesFrom(graph(""), HANDLE);

        assertThat(fromHandle)
                .contains(
                        new Edge(
                                s(HANDLE),
                                s(PORT_GO),
                                ReferenceKind.CALL,
                                Resolution.RESOLVED,
                                5,
                                Optional.empty(),
                                false),
                        new Edge(
                                s(HANDLE),
                                s(SERVICE_GO),
                                ReferenceKind.CALL,
                                Resolution.DISPATCH,
                                5,
                                Optional.of(s(PORT_GO)),
                                false));
        // super.go() is bound statically, and a library method is not expanded
        assertThat(fromHandle)
                .filteredOn(e -> e.line() == 7 || e.line() == 8)
                .extracting(e -> e.resolution())
                .containsOnly(Resolution.RESOLVED)
                .hasSize(2);
    }

    @Test
    void aDispatchExpansionIsTransitiveAndKeepsANameMatchAsName() {
        at.symbol(SymbolKind.CLASS, "a.Sub", "src/main/java/a/Sub.java", 1, 5)
                .method("a.Sub#go()", "src/main/java/a/Sub.java", 2, 4)
                .override("a.Sub#go()", SERVICE_GO)
                .reference(ref(RUN, PORT_GO, ReferenceKind.CALL, API_PATH, 21, 1, Confidence.NAME));

        GraphDocument doc = graph("");

        assertThat(edgesFrom(doc, HANDLE))
                .filteredOn(e -> e.resolution() == Resolution.DISPATCH)
                .extracting(e -> e.to().value())
                .containsExactly(SERVICE_GO, "a.Sub#go()");
        assertThat(edgesFrom(doc, RUN))
                .filteredOn(e -> e.via().isPresent())
                .extracting(Edge::resolution)
                .containsOnly(Resolution.NAME)
                .hasSize(2);
    }

    @Test
    void anUnresolvedCallIsANameEdgeToItsName() {
        assertThat(edgesFrom(graph(""), HANDLE))
                .contains(new Edge(
                        s(HANDLE), s("?#mystery(2)"), ReferenceKind.CALL, Resolution.NAME, 6, Optional.empty(), false));
    }

    @Test
    void containmentEdgesFoldLambdasAndAnonymousClassesIntoTheirMember() {
        assertThat(edgesFrom(graph(""), RUN))
                .extracting(Edge::kind, e -> e.to().value())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(ReferenceKind.CONTAINS_LAMBDA, LAMBDA),
                        org.assertj.core.groups.Tuple.tuple(ReferenceKind.CONTAINS_CLASS, ANON));
    }

    @Test
    void aFetcherRegisteredThroughAWrapperIsAWrapperEdge() {
        List<Edge> fromWire = edgesFrom(graph(""), WIRE);

        assertThat(fromWire)
                .contains(
                        new Edge(s(WIRE), s(SYNC), ReferenceKind.CALL, Resolution.RESOLVED, 5, Optional.empty(), true),
                        new Edge(
                                s(WIRE),
                                s(RESOLVE),
                                ReferenceKind.METHOD_REF,
                                Resolution.RESOLVED,
                                6,
                                Optional.of(s(SYNC)),
                                true));
        // The type use is not through the wrapper, nor is a reference before the wrapper's call
        assertThat(fromWire)
                .filteredOn(e -> e.kind() == ReferenceKind.TYPE_USE)
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.via()).isEmpty();
                    assertThat(e.crossCutting()).isFalse();
                });
    }

    @Test
    void aReferenceToTheFetcherBeforeTheWrappersCallIsNoWrapperEdge() {
        at.methodRef(WIRE, RESOLVE, WIRING_PATH, 4);

        assertThat(edgesFrom(graph(""), WIRE))
                .filteredOn(e -> e.line() == 4)
                .singleElement()
                .satisfies(e -> assertThat(e.via()).isEmpty());
    }

    @Test
    void edgesInsideACrossCuttingSymbolAreMarked() {
        at.type("b.Wrap", "src/main/java/b/Wrap.java", 1, 10)
                .method(SYNC, "src/main/java/b/Wrap.java", 2, 8)
                .call(SYNC, "b.Log#log()", "src/main/java/b/Wrap.java", 4);

        assertThat(edgesFrom(graph(""), SYNC)).singleElement().satisfies(e -> {
            assertThat(e.crossCutting()).isTrue();
            assertThat(e.via()).isEmpty();
        });
        assertThat(edgesFrom(graph(""), HANDLE)).extracting(Edge::crossCutting).containsOnly(false);
    }

    @Test
    void entryPointsCarryTheirKindDisplayAndDetail() {
        GraphDocument doc = graph("");

        assertThat(doc.entryPoints())
                .filteredOn(e -> e.symbol().value().equals(RESOLVE))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.kind()).isEqualTo(EntryPointKind.GRAPHQL_QUERY);
                    assertThat(e.display()).isEqualTo("GraphQL query resolve");
                    assertThat(e.detail())
                            .containsExactly(
                                    Map.entry("at", WIRING_PATH + ":4"),
                                    Map.entry("field", "resolve"),
                                    Map.entry("type", "Query"),
                                    Map.entry("wrapper", SYNC));
                });
        assertThat(doc.entryPoints())
                .extracting(e -> e.kind())
                .containsExactly(EntryPointKind.REST, EntryPointKind.TEST, EntryPointKind.GRAPHQL_QUERY);
    }

    @Test
    void aCrossCuttingEntryPointSaysSo() {
        at.method("a.Filter#doFilter()", "src/main/java/a/Filter.java", 2, 4)
                .entryPoint(new EntryPointFact(
                        s("a.Filter#doFilter()"), EntryPointKind.SERVLET_FILTER, "Filter Filter", true, Map.of()));

        JsonNode filter = JSON.readTree(json(graph("")))
                .path("entryPoints")
                .valueStream()
                .filter(e -> e.path("kind").asString().equals("SERVLET_FILTER"))
                .findFirst()
                .orElseThrow();

        assertThat(filter.path("crossCutting").asBoolean()).isTrue();
        assertThat(filter.has("detail")).isFalse();
    }

    @Test
    void anIdOutsideTheFormatIsSkippedAndCounted() {
        SymbolFact odd = new SymbolFact(
                s("a.Api#<odd>#x"),
                SymbolKind.METHOD,
                "x",
                "x",
                Optional.empty(),
                new SourceLocation(RepoPath.of(API_PATH), LineRange.of(31, 32)),
                new NamePosition(31, 1, 2),
                Optional.of(s("a.Api")),
                Set.of(),
                List.of());
        at.symbol(odd).reference(ref("a.Api#<odd>#x", HANDLE, ReferenceKind.CALL, API_PATH, 31));

        GraphDocument doc = graph("");

        assertThat(doc.skipped()).isEqualTo(2);
        assertThat(symbol(doc, "a.Api#<odd>#x")).isEmpty();
        assertThat(validate("skeptic-graph.v1.json", json(doc))).isEmpty();
        assertThat(JSON.readTree(json(doc)).path("skipped").asInt()).isEqualTo(2);
    }

    @Test
    void optionalKeysAreLeftOutWhenEmpty() {
        JsonNode root = JSON.readTree(json(graph("")));
        JsonNode type = root.path("symbols")
                .valueStream()
                .filter(x -> x.path("id").asString().equals("a.Port"))
                .findFirst()
                .orElseThrow();
        JsonNode edge = root.path("edges").get(0);

        assertThat(type.has("enclosing")).isFalse();
        assertThat(type.has("overrides")).isFalse();
        assertThat(type.has("parameterCount")).isFalse();
        assertThat(type.has("extends")).isFalse();
        assertThat(type.path("lines").size()).isEqualTo(2);
        assertThat(edge.has("via")).isFalse();
        assertThat(edge.has("crossCutting")).isFalse();
    }
}
