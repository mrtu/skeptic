package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What {@link CodeFacts} must report for {@link #SOURCES}. The real index parses them, and a fake builds
 * the same facts by hand. Note the package does not match the directory, as in netspring.
 *
 * <p><b>Provisional until spike S1 reports</b>, in particular the lambda id format
 * {@code Type#method(params)$lambda1}.
 */
public abstract class CodeFactsContract {
    public static final CommitSha COMMIT = CommitSha.of("c".repeat(40));
    public static final CommitSha NOT_INDEXED = CommitSha.of("d".repeat(40));

    public static final String GREETER = """
            package io.example.app;

            public interface Greeter {
                String greet(String name);
            }
            """;

    public static final String HELLO = """
            package io.example.app;

            public class Hello implements Greeter {
                @Override
                public String greet(String name) {
                    return helper(name);
                }

                private String helper(String name) {
                    return "Hello " + name;
                }
            }
            """;

    public static final String APP = """
            package io.example.app;

            public class App {
                public static void main(String[] args) {
                    Greeter g = new Hello();
                    g.greet("x");
                    Runnable r = () -> new Hello().greet("y");
                    r.run();
                }
            }
            """;

    public static final String GENERIC = """
            package io.example.app;

            import java.util.List;

            public class Generic<T> {
                private T value;

                public T get() { return value; }
                public void set(T v) { value = v; }

                public static class Nested {
                    public void nested() {}
                }
            }
            """;

    public static final String OVERLOAD = """
            package io.example.app;

            public class Overload {
                public void process(String s) {}
                public void process(int x) {}
                public void process(String s, int x) {}

                public void caller() {
                    process("text");
                    process(42);
                    process("text", 42);
                    java.util.function.Consumer<String> ref = this::process;
                    Unknown.missing("unresolved");
                }
            }
            """;

    /** Repo path to content. Indexed together at {@link #COMMIT}. */
    public static final Map<String, String> SOURCES = Map.of(
            "core/src/Greeter.java", GREETER,
            "core/src/Hello.java", HELLO,
            "app/App.java", APP,
            "app/Generic.java", GENERIC,
            "app/Overload.java", OVERLOAD);

    public static final SymbolId GREETER_ID = SymbolId.of("io.example.app.Greeter");
    public static final SymbolId GREET = SymbolId.of("io.example.app.Greeter#greet(java.lang.String)");
    public static final SymbolId HELLO_ID = SymbolId.of("io.example.app.Hello");
    public static final SymbolId HELLO_INIT = SymbolId.of("io.example.app.Hello#Hello()");
    public static final SymbolId HELLO_GREET = SymbolId.of("io.example.app.Hello#greet(java.lang.String)");
    public static final SymbolId HELPER = SymbolId.of("io.example.app.Hello#helper(java.lang.String)");
    public static final SymbolId APP_ID = SymbolId.of("io.example.app.App");
    public static final SymbolId MAIN = SymbolId.of("io.example.app.App#main(java.lang.String[])");
    public static final SymbolId LAMBDA = SymbolId.of("io.example.app.App#main(java.lang.String[])$lambda1");
    public static final SymbolId GENERIC_ID = SymbolId.of("io.example.app.Generic");
    public static final SymbolId GENERIC_GET = SymbolId.of("io.example.app.Generic#get()");
    public static final SymbolId GENERIC_SET = SymbolId.of("io.example.app.Generic#set(java.lang.Object)");
    public static final SymbolId NESTED = SymbolId.of("io.example.app.Generic$Nested");
    public static final SymbolId NESTED_METHOD = SymbolId.of("io.example.app.Generic$Nested#nested()");
    public static final SymbolId OVERLOAD_ID = SymbolId.of("io.example.app.Overload");
    public static final SymbolId PROCESS_STRING = SymbolId.of("io.example.app.Overload#process(java.lang.String)");
    public static final SymbolId PROCESS_INT = SymbolId.of("io.example.app.Overload#process(int)");
    public static final SymbolId PROCESS_BOTH = SymbolId.of("io.example.app.Overload#process(java.lang.String,int)");
    public static final SymbolId CALLER = SymbolId.of("io.example.app.Overload#caller()");
    public static final SymbolId UNRESOLVED = SymbolId.of("?#missing(1)");

    /** Indexes {@link #SOURCES} at {@link #COMMIT} and nothing else. */
    protected abstract CodeFacts index(CommitSha commit, Map<String, String> sources);

    protected CodeFacts facts;

    @BeforeEach
    void indexSources() {
        facts = index(COMMIT, SOURCES);
    }

    private static RepoPath p(String path) {
        return RepoPath.of(path);
    }

    @Test
    void reportsIndexStatus() {
        assertThat(facts.status(COMMIT)).hasValueSatisfying(s -> {
            assertThat(s.state()).isEqualTo(IndexStatus.State.READY);
            assertThat(s.files()).isEqualTo(5);
        });
        assertThat(facts.status(NOT_INDEXED)).isEmpty();
        assertThat(facts.symbol(NOT_INDEXED, MAIN)).isEmpty();
    }

    @Test
    void declaresSymbolsWithLocations() {
        SymbolFact helper = facts.symbol(COMMIT, HELPER).orElseThrow();
        assertThat(helper.kind()).isEqualTo(SymbolKind.METHOD);
        assertThat(helper.name()).isEqualTo("helper");
        assertThat(helper.location().path()).isEqualTo(p("core/src/Hello.java"));
        assertThat(helper.location().lines().start()).isEqualTo(9);
        assertThat(helper.location().lines().end()).isEqualTo(11);
        assertThat(helper.enclosing()).contains(HELLO_ID);
        assertThat(facts.symbol(COMMIT, GREETER_ID).orElseThrow().kind()).isEqualTo(SymbolKind.INTERFACE);
        assertThat(facts.symbol(COMMIT, LAMBDA).orElseThrow().kind()).isEqualTo(SymbolKind.LAMBDA);
    }

    @Test
    void findsTheInnermostSymbolAtAPosition() {
        assertThat(facts.symbolAt(COMMIT, p("core/src/Hello.java"), 10, 20)).contains(HELPER);
        assertThat(facts.symbolAt(COMMIT, p("app/App.java"), 7, 30)).contains(LAMBDA);
        assertThat(facts.symbolAt(COMMIT, p("app/App.java"), 1, 1)).isEmpty();
    }

    @Test
    void listsSymbolsOfAFileInSourceOrder() {
        assertThat(facts.symbolsIn(COMMIT, p("core/src/Hello.java")))
                .extracting(SymbolFact::id)
                .containsSubsequence(HELLO_ID, HELLO_GREET, HELPER);
    }

    @Test
    void searchesByName() {
        assertThat(facts.search(COMMIT, "HELP", 10)).extracting(SymbolFact::id).contains(HELPER);
    }

    @Test
    void recordsCallsAgainstTheStaticTarget() {
        // g.greet("x") targets the interface method. Dispatch to Hello#greet is CodeIntel's job
        assertThat(facts.referencesTo(COMMIT, GREET))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::from, ReferenceFact::line, ReferenceFact::confidence)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(MAIN, 6, Confidence.RESOLVED));
        assertThat(facts.referencesTo(COMMIT, HELLO_GREET))
                .extracting(ReferenceFact::from)
                .containsExactly(LAMBDA);
    }

    @Test
    void referencesFromExcludeNestedLambdas() {
        assertThat(facts.referencesFrom(COMMIT, HELLO_GREET))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::target)
                .containsExactly(HELPER);
        assertThat(facts.referencesFrom(COMMIT, MAIN))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::target)
                .doesNotContain(HELLO_GREET);
        assertThat(facts.referencesFrom(COMMIT, MAIN))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(ReferenceFact::target, ReferenceFact::line)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(HELLO_INIT, 5));
    }

    @Test
    void recordsOverridesInBothDirections() {
        assertThat(facts.overriddenBy(COMMIT, GREET)).containsExactly(HELLO_GREET);
        assertThat(facts.overrides(COMMIT, HELLO_GREET)).containsExactly(GREET);
        assertThat(facts.overrides(COMMIT, HELPER)).isEmpty();
    }

    @Test
    void findsTheMainEntryPoint() {
        assertThat(facts.entryPoints(COMMIT))
                .extracting(EntryPointFact::symbol, EntryPointFact::kind)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(MAIN, EntryPointKind.MAIN));
    }

    // Entry points of every kind (IDX-2, DESIGN §9.5)

    public static final CommitSha ENTRY_COMMIT = CommitSha.of("e".repeat(40));

    /** Sources with an entry point of every kind, indexed at {@link #ENTRY_COMMIT} by {@link #indexEntryPoints}. */
    public static final Map<String, String> ENTRY_SOURCES =
            Map.of("entry/Stubs.java", """
            package io.example.entry;

            @interface RestController {}
            @interface PostMapping { String[] value() default {}; }
            @interface ControllerAdvice {}
            @interface ExceptionHandler { Class<?>[] value() default {}; }
            @interface PostConstruct {}
            @interface Test {}
            abstract class BaseJavaMigration { public abstract void migrate(Object context); }
            interface DataFetcher { Object get(Object env); }
            class TypeRuntimeWiring {
                static Builder newTypeWiring(String type) { return new Builder(); }
                static class Builder { Builder dataFetcher(String field, DataFetcher fetcher) { return this; } }
            }
            """, "servlet/Filter.java", """
            package io.example.servlet;

            public interface Filter { void doFilter(Object request, Object response, Object chain); }
            """, "entry/Entries.java", """
            package io.example.entry;

            import java.util.concurrent.Executors;

            public class Entries {
                Object fetch(Object env) { return null; }
                DataFetcher factory(Class<?> type) { return env -> null; }
                DataFetcher sync(DataFetcher fetcher) { return fetcher; }
                void wire() {
                    TypeRuntimeWiring.Builder query = TypeRuntimeWiring.newTypeWiring("Query");
                    query.dataFetcher("one", sync(this::fetch));
                    TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("two", this::fetch);
                    TypeRuntimeWiring.Builder org = TypeRuntimeWiring.newTypeWiring("Org");
                    org.dataFetcher("a", factory(String.class));
                    org.dataFetcher("b", factory(String.class));
                    Executors.newSingleThreadExecutor().execute(this::work);
                }
                void work() {}
                @PostConstruct void init() {}
                @Test void checks() {}
                public static void main(String[] args) {}
            }

            @RestController
            class Api {
                @PostMapping({"/a", "/b"})
                void post() {}
            }

            @ControllerAdvice
            class Advice {
                @ExceptionHandler(IllegalStateException.class)
                void handle(IllegalStateException e) {}
            }

            class AuthFilter implements io.example.servlet.Filter {
                public void doFilter(Object a, Object b, Object c) {}
            }

            class V1__Init extends BaseJavaMigration {
                public void migrate(Object context) {}
            }
            """);

    private static final String E = "io.example.entry.";
    private static final String AT = "entry/Entries.java:";

    /** What {@link #ENTRY_SOURCES} declares, detail included: the {@code EntryDetail} convention of the index. */
    public static final List<EntryPointFact> ENTRY_POINTS = List.of(
            new EntryPointFact(
                    SymbolId.of(E + "Entries#fetch(java.lang.Object)"),
                    EntryPointKind.GRAPHQL_QUERY,
                    "GraphQL query one",
                    false,
                    Map.of(
                            "type",
                            "Query",
                            "field",
                            "one",
                            "wrapper",
                            E + "Entries#sync(" + E + "DataFetcher)",
                            "at",
                            AT + "11")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#fetch(java.lang.Object)"),
                    EntryPointKind.GRAPHQL_MUTATION,
                    "GraphQL mutation two",
                    false,
                    Map.of("type", "Mutation", "field", "two", "at", AT + "12")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#factory(java.lang.Class)"),
                    EntryPointKind.GRAPHQL_FIELD,
                    "GraphQL field Org.a (via Entries#factory)",
                    false,
                    Map.of(
                            "type",
                            "Org",
                            "field",
                            "a",
                            "via",
                            E + "Entries#factory(java.lang.Class)",
                            "at",
                            AT + "14")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#factory(java.lang.Class)"),
                    EntryPointKind.GRAPHQL_FIELD,
                    "GraphQL field Org.b (via Entries#factory)",
                    false,
                    Map.of(
                            "type",
                            "Org",
                            "field",
                            "b",
                            "via",
                            E + "Entries#factory(java.lang.Class)",
                            "at",
                            AT + "15")),
            new EntryPointFact(
                    SymbolId.of(E + "Api#post()"),
                    EntryPointKind.REST,
                    "POST /a",
                    false,
                    Map.of("verb", "POST", "path", "/a", "class", E + "Api", "at", AT + "27")),
            new EntryPointFact(
                    SymbolId.of(E + "Api#post()"),
                    EntryPointKind.REST,
                    "POST /b",
                    false,
                    Map.of("verb", "POST", "path", "/b", "class", E + "Api", "at", AT + "27")),
            new EntryPointFact(
                    SymbolId.of(E + "Advice#handle(java.lang.IllegalStateException)"),
                    EntryPointKind.ERROR_HANDLER,
                    "Error handler Advice#handle",
                    true,
                    Map.of("class", E + "Advice", "exception", "java.lang.IllegalStateException", "at", AT + "33")),
            new EntryPointFact(
                    SymbolId.of(E + "AuthFilter#doFilter(java.lang.Object,java.lang.Object,java.lang.Object)"),
                    EntryPointKind.SERVLET_FILTER,
                    "Filter AuthFilter (every matching request)",
                    true,
                    Map.of("class", E + "AuthFilter", "at", AT + "36")),
            new EntryPointFact(
                    SymbolId.of(E + "V1__Init#migrate(java.lang.Object)"),
                    EntryPointKind.MIGRATION,
                    "Migration V1__Init",
                    false,
                    Map.of("class", E + "V1__Init", "at", AT + "40")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#work()"),
                    EntryPointKind.BACKGROUND,
                    "Background task in Entries#wire",
                    false,
                    Map.of("scheduler", "ExecutorService#execute", "at", AT + "16")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#init()"),
                    EntryPointKind.LIFECYCLE,
                    "Startup Entries#init",
                    false,
                    Map.of("phase", "startup", "at", AT + "19")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#checks()"),
                    EntryPointKind.TEST,
                    "Test Entries#checks",
                    false,
                    Map.of("at", AT + "20")),
            new EntryPointFact(
                    SymbolId.of(E + "Entries#main(java.lang.String[])"),
                    EntryPointKind.MAIN,
                    "Main Entries",
                    false,
                    Map.of("at", AT + "21")));

    /**
     * Indexes {@link #ENTRY_SOURCES} at {@code commit}. Empty, the default, skips the entry point tests, for a fake
     * whose facts are built by hand.
     */
    protected Optional<CodeFacts> indexEntryPoints(CommitSha commit, Map<String, String> sources) {
        return Optional.empty();
    }

    @Test
    void everyEntryPointKindRoundTripsWithItsDetail() {
        Optional<CodeFacts> entries = indexEntryPoints(ENTRY_COMMIT, ENTRY_SOURCES);
        org.junit.jupiter.api.Assumptions.assumeTrue(entries.isPresent(), "facts built by hand");

        List<EntryPointFact> found = entries.get().entryPoints(ENTRY_COMMIT);

        assertThat(found).containsExactlyInAnyOrderElementsOf(ENTRY_POINTS);
        assertThat(found).extracting(EntryPointFact::kind).containsAll(List.of(EntryPointKind.values()));
    }

    @Test
    void oneSymbolMayBeSeveralEntryPoints() {
        Optional<CodeFacts> entries = indexEntryPoints(ENTRY_COMMIT, ENTRY_SOURCES);
        org.junit.jupiter.api.Assumptions.assumeTrue(entries.isPresent(), "facts built by hand");

        List<EntryPointFact> found = entries.get().entryPoints(ENTRY_COMMIT);

        assertThat(found)
                .filteredOn(e -> e.symbol().equals(SymbolId.of(E + "Entries#factory(java.lang.Class)")))
                .extracting(e -> e.detail().get("field"))
                .containsExactlyInAnyOrder("a", "b");
        assertThat(found)
                .filteredOn(e -> e.symbol().equals(SymbolId.of(E + "Entries#fetch(java.lang.Object)")))
                .extracting(EntryPointFact::kind)
                .containsExactlyInAnyOrder(EntryPointKind.GRAPHQL_QUERY, EntryPointKind.GRAPHQL_MUTATION);
        assertThat(found)
                .filteredOn(e -> e.symbol().equals(SymbolId.of(E + "Api#post()")))
                .extracting(EntryPointFact::displayName)
                .containsExactlyInAnyOrder("POST /a", "POST /b");
    }

    @Test
    void containsLambdaEdgeFromEnclosingMethod() {
        // main contains a lambda, so there should be a CONTAINS_LAMBDA edge from MAIN to LAMBDA
        assertThat(facts.referencesFrom(COMMIT, MAIN))
                .filteredOn(r -> r.kind() == ReferenceKind.CONTAINS_LAMBDA)
                .extracting(ReferenceFact::target)
                .containsExactly(LAMBDA);
    }

    @Test
    void referenceAtFindsCallAtPosition() {
        // Line 6, column 11 is inside "g.greet(" call
        Optional<ReferenceFact> ref = facts.referenceAt(COMMIT, RepoPath.of("app/App.java"), 6, 11);
        assertThat(ref).hasValueSatisfying(r -> {
            assertThat(r.target()).isEqualTo(GREET);
            assertThat(r.kind()).isEqualTo(ReferenceKind.CALL);
        });
    }

    @Test
    void referencesInListsAllReferencesInFile() {
        List<ReferenceFact> refs = facts.referencesIn(COMMIT, RepoPath.of("app/App.java"));
        assertThat(refs).isNotEmpty();
        assertThat(refs).extracting(ReferenceFact::kind).contains(ReferenceKind.CONSTRUCTOR_CALL, ReferenceKind.CALL);
    }

    @Test
    void bulkSymbolsStreamMustBeClosed() {
        try (var stream = facts.symbols(COMMIT)) {
            assertThat(stream).isNotNull();
            long count = stream.count();
            assertThat(count).isGreaterThan(0);
        }
    }

    @Test
    void bulkReferencesStreamMustBeClosed() {
        try (var stream = facts.references(COMMIT)) {
            assertThat(stream).isNotNull();
            long count = stream.count();
            assertThat(count).isGreaterThan(0);
        }
    }

    @Test
    void resolvesOverloadsBySignature() {
        assertThat(facts.symbol(COMMIT, PROCESS_STRING).orElseThrow().name()).isEqualTo("process");
        assertThat(facts.symbol(COMMIT, PROCESS_INT).orElseThrow().name()).isEqualTo("process");
        assertThat(facts.symbol(COMMIT, PROCESS_BOTH).orElseThrow().name()).isEqualTo("process");
        assertThat(facts.referencesFrom(COMMIT, CALLER))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL)
                .extracting(ReferenceFact::target)
                .contains(PROCESS_STRING, PROCESS_INT, PROCESS_BOTH);
    }

    @Test
    void handlesGenericTypes() {
        SymbolFact generic = facts.symbol(COMMIT, GENERIC_ID).orElseThrow();
        assertThat(generic.kind()).isEqualTo(SymbolKind.CLASS);
        assertThat(facts.symbol(COMMIT, GENERIC_GET)).isPresent();
        assertThat(facts.symbol(COMMIT, GENERIC_SET)).isPresent();
    }

    @Test
    void handlesNestedTypes() {
        SymbolFact nested = facts.symbol(COMMIT, NESTED).orElseThrow();
        assertThat(nested.kind()).isEqualTo(SymbolKind.CLASS);
        assertThat(nested.enclosing()).contains(GENERIC_ID);
        assertThat(facts.symbol(COMMIT, NESTED_METHOD)).isPresent();
    }

    @Test
    void handlesMethodReferences() {
        assertThat(facts.referencesFrom(COMMIT, CALLER))
                .filteredOn(r -> r.kind() == ReferenceKind.METHOD_REF)
                .extracting(ReferenceFact::target)
                .contains(PROCESS_STRING);
    }

    @Test
    void referencesOfKindsAreTheReferencesOfThoseKindsOnly() {
        List<ReferenceFact> all;
        try (var stream = facts.references(COMMIT)) {
            all = stream.toList();
        }
        Set<ReferenceKind> kinds = Set.of(ReferenceKind.METHOD_REF, ReferenceKind.CONSTRUCTOR_CALL);
        try (var stream = facts.references(COMMIT, kinds)) {
            assertThat(stream.toList())
                    .isNotEmpty()
                    .containsExactlyInAnyOrderElementsOf(
                            all.stream().filter(r -> kinds.contains(r.kind())).toList());
        }
        try (var stream = facts.references(COMMIT, Set.of())) {
            assertThat(stream).isEmpty();
        }
        try (var stream = facts.references(NOT_INDEXED, kinds)) {
            assertThat(stream).isEmpty();
        }
    }

    @Test
    void referencesToALimitAreTheFirstOfThemInOrder() {
        List<ReferenceFact> all = facts.referencesTo(COMMIT, PROCESS_STRING);
        assertThat(all).hasSizeGreaterThanOrEqualTo(2);

        assertThat(facts.referencesTo(COMMIT, PROCESS_STRING, 1)).containsExactly(all.getFirst());
        assertThat(facts.referencesTo(COMMIT, PROCESS_STRING, all.size() + 5)).isEqualTo(all);
        assertThat(facts.referencesTo(COMMIT, PROCESS_STRING, 0)).isEmpty();
        assertThat(facts.referencesTo(NOT_INDEXED, PROCESS_STRING, 5)).isEmpty();
    }

    @Test
    void methodsAnnotatedAreTheMethodsCarryingTheAnnotation() {
        List<SymbolFact> expected;
        try (var stream = facts.symbols(COMMIT)) {
            expected = stream.filter(s -> s.kind() == SymbolKind.METHOD
                            && s.annotations().stream().anyMatch(a -> a.endsWith("Override")))
                    .sorted(Comparator.comparing(SymbolFact::id))
                    .toList();
        }
        assertThat(facts.methodsAnnotated(COMMIT, Set.of("Override"))).isEqualTo(expected);
        assertThat(facts.methodsAnnotated(COMMIT, Set.of("NoSuchAnnotation"))).isEmpty();
        assertThat(facts.methodsAnnotated(NOT_INDEXED, Set.of("Override"))).isEmpty();
    }

    @Test
    void aSnapshotReadsTheSameFactsAndANestedOneJoinsIt() {
        Optional<IndexStatus> status = facts.status(COMMIT);

        Optional<IndexStatus> read = facts.snapshot(f -> f.status(COMMIT));
        Optional<SymbolFact> nested = facts.snapshot(f -> f.snapshot(g -> g.symbol(COMMIT, HELPER)));
        Optional<IndexStatus> notIndexed = facts.snapshot(f -> f.status(NOT_INDEXED));

        assertThat(read).isEqualTo(status);
        assertThat(nested).isPresent().isEqualTo(facts.symbol(COMMIT, HELPER));
        assertThat(notIndexed).isEmpty();
        long streamed = facts.snapshot(f -> {
            try (var stream = f.symbols(COMMIT)) {
                return stream.count();
            }
        });
        try (var stream = facts.symbols(COMMIT)) {
            assertThat(streamed).isEqualTo(stream.count());
        }
    }

    @Test
    void handlesUnresolvedCalls() {
        assertThat(facts.referencesFrom(COMMIT, CALLER))
                .filteredOn(r -> r.kind() == ReferenceKind.CALL && r.confidence() == Confidence.NAME)
                .extracting(ReferenceFact::target)
                .contains(UNRESOLVED);
    }
}
