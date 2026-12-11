package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.entry.EntryDetail;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * GraphQL fetchers (DESIGN §9.5, S6b): the parent type of each {@code dataFetcher} is found however the wiring
 * builder travels, and the resolver through wrappers and factories. Each test indexes one wiring class against
 * graphql-shaped stubs.
 */
class GraphQlEntryPointsTest {

    private static final CommitSha COMMIT = IndexFixture.sha('e');

    private static final Map<String, String> STUBS = Map.of(
            "stubs/DataFetcher.java",
            """
            package g;
            public interface DataFetcher<T> {
                T get(Object environment);
            }
            """,
            "stubs/TypeRuntimeWiring.java",
            """
            package g;
            public class TypeRuntimeWiring {
                public static Builder newTypeWiring(String typeName) {
                    return new Builder();
                }
                public static class Builder {
                    public Builder dataFetcher(String fieldName, DataFetcher<?> fetcher) {
                        return this;
                    }
                }
            }
            """,
            "stubs/RuntimeWiring.java",
            """
            package g;
            import java.util.function.UnaryOperator;
            public class RuntimeWiring {
                public static Builder newRuntimeWiring() {
                    return new Builder();
                }
                public static class Builder {
                    public Builder type(TypeRuntimeWiring.Builder builder) {
                        return this;
                    }
                    public Builder type(String typeName, UnaryOperator<TypeRuntimeWiring.Builder> configure) {
                        return this;
                    }
                }
            }
            """,
            "app/Fetchers.java",
            """
            package app;
            import g.DataFetcher;
            public class Fetchers {
                public interface Fn<T> {
                    T apply(Object environment);
                }
                public <T> DataFetcher<T> sync(Fn<T> fn) {
                    return fn::apply;
                }
                public <T> DataFetcher<T> async(Fn<T> fn) {
                    return fn::apply;
                }
                public DataFetcher<Object> org(Class<?> entity) {
                    return env -> null;
                }
            }
            """);

    private static final String SYNC = "app.Fetchers#sync(app.Fetchers$Fn)";
    private static final String ASYNC = "app.Fetchers#async(app.Fetchers$Fn)";

    @TempDir
    Path temp;

    private IndexFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new IndexFixture(temp);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    /** Indexes the stubs and a class {@code app.W} with {@code body}, and returns its report. */
    private IndexReport index(String body) {
        Map<String, String> sources = new HashMap<>(STUBS);
        sources.put("app/W.java", """
                package app;
                import g.DataFetcher;
                import g.RuntimeWiring;
                import g.TypeRuntimeWiring;
                import static g.TypeRuntimeWiring.newTypeWiring;
                public class W {
                    private final Fetchers f = new Fetchers();
                    Object a(Object env) { return null; }
                    Object b(Object env) { return null; }
                """ + body + "\n}\n");
        IndexReport report = fixture.index(COMMIT, sources);
        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
        return report;
    }

    /** {@code KIND Type.field -> symbol}, sorted. */
    private List<String> fetchers() {
        return fixture.facts().entryPoints(COMMIT).stream()
                .filter(e -> e.detail().containsKey(EntryDetail.FIELD))
                .map(e -> e.kind() + " " + e.detail().get(EntryDetail.TYPE) + "."
                        + e.detail().get(EntryDetail.FIELD) + " -> "
                        + e.symbol().value())
                .sorted()
                .toList();
    }

    @Test
    void aBuilderHeldInAVariableNamesItsParentType() {
        index("""
                void wire() {
                    TypeRuntimeWiring.Builder query = TypeRuntimeWiring.newTypeWiring("Query");
                    query.dataFetcher("a", f.sync(this::a));
                }
                """);

        assertThat(fetchers()).containsExactly("GRAPHQL_QUERY Query.a -> app.W#a(java.lang.Object)");
    }

    @Test
    void aBuilderPassedToAHelperNamesEveryTypeItIsPassedFor() {
        index("""
                void wire() {
                    register(newTypeWiring("Mutation"));
                    TypeRuntimeWiring.Builder experiment = newTypeWiring("Experiment");
                    register(experiment);
                }
                void register(TypeRuntimeWiring.Builder builder) {
                    builder.dataFetcher("a", f.sync(this::a));
                }
                """);

        assertThat(fetchers())
                .containsExactly(
                        "GRAPHQL_FIELD Experiment.a -> app.W#a(java.lang.Object)",
                        "GRAPHQL_MUTATION Mutation.a -> app.W#a(java.lang.Object)");
    }

    @Test
    void aChainedBuilderNamesItsParentType() {
        index("""
                TypeRuntimeWiring.Builder wire() {
                    return newTypeWiring("Query")
                            .dataFetcher("a", f.sync(this::a))
                            .dataFetcher("b", f.async(this::b));
                }
                """);

        assertThat(fetchers())
                .containsExactly(
                        "GRAPHQL_QUERY Query.a -> app.W#a(java.lang.Object)",
                        "GRAPHQL_QUERY Query.b -> app.W#b(java.lang.Object)");
        assertThat(fixture.facts().entryPoints(COMMIT))
                .extracting(e -> e.detail().get(EntryDetail.WRAPPER))
                .containsExactly(SYNC, ASYNC);
    }

    @Test
    void aFieldAssignedOnceWithAConstantTypeName() {
        index("""
                private static final String MUTATION = "Mutation";
                private final TypeRuntimeWiring.Builder mutations = newTypeWiring(MUTATION);
                void wire() {
                    mutations.dataFetcher("a", f.sync(this::a));
                    this.mutations.dataFetcher("b", f.sync(this::b));
                }
                """);

        assertThat(fetchers())
                .containsExactly(
                        "GRAPHQL_MUTATION Mutation.a -> app.W#a(java.lang.Object)",
                        "GRAPHQL_MUTATION Mutation.b -> app.W#b(java.lang.Object)");
    }

    @Test
    void aLocalReassignedNamesTheTypeOfTheLastAssignmentBeforeTheUse() {
        index("""
                void wire() {
                    TypeRuntimeWiring.Builder builder = newTypeWiring("Query");
                    builder.dataFetcher("a", f.sync(this::a));
                    builder = newTypeWiring("Mutation");
                    builder.dataFetcher("b", f.sync(this::b));
                }
                """);

        assertThat(fetchers())
                .containsExactly(
                        "GRAPHQL_MUTATION Mutation.b -> app.W#b(java.lang.Object)",
                        "GRAPHQL_QUERY Query.a -> app.W#a(java.lang.Object)");
    }

    @Test
    void aHelperReturningABuilderAndALambdaParameterNameTheirTypes() {
        index("""
                TypeRuntimeWiring.Builder org() {
                    return newTypeWiring("Org");
                }
                void wire() {
                    org().dataFetcher("a", f.sync(this::a));
                    RuntimeWiring.newRuntimeWiring().type("User", user -> user.dataFetcher("b", f.sync(this::b)));
                }
                """);

        assertThat(fetchers())
                .containsExactly(
                        "GRAPHQL_FIELD Org.a -> app.W#a(java.lang.Object)",
                        "GRAPHQL_FIELD User.b -> app.W#b(java.lang.Object)");
    }

    @Test
    void aFactoryIsTheSymbolOfEveryFieldBoundThroughIt() {
        index("""
                void wire() {
                    TypeRuntimeWiring.Builder experiment = newTypeWiring("Experiment");
                    experiment.dataFetcher("org", f.org(String.class));
                    experiment.dataFetcher("owner", f.org(Integer.class));
                }
                """);

        List<EntryPointFact> found = fixture.facts().entryPoints(COMMIT);
        assertThat(found)
                .extracting(
                        e -> e.symbol().value(),
                        EntryPointFact::displayName,
                        e -> e.detail().get(EntryDetail.VIA))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "app.Fetchers#org(java.lang.Class)",
                                "GraphQL field Experiment.org (via Fetchers#org)",
                                "app.Fetchers#org(java.lang.Class)"),
                        org.assertj.core.groups.Tuple.tuple(
                                "app.Fetchers#org(java.lang.Class)",
                                "GraphQL field Experiment.owner (via Fetchers#org)",
                                "app.Fetchers#org(java.lang.Class)"));
        assertThat(found).allSatisfy(e -> {
            assertThat(e.kind()).isEqualTo(EntryPointKind.GRAPHQL_FIELD);
            assertThat(e.crossCutting()).isFalse();
            assertThat(e.detail()).doesNotContainKey(EntryDetail.WRAPPER);
        });
    }

    @Test
    void lambdasAnonymousFetchersAndFetchersHeldInVariablesResolve() {
        index("""
                void wire() {
                    TypeRuntimeWiring.Builder query = newTypeWiring("Query");
                    query.dataFetcher("l", env -> a(env));
                    query.dataFetcher("anon", new DataFetcher<Object>() {
                        @Override
                        public Object get(Object environment) {
                            return b(environment);
                        }
                    });
                    DataFetcher<Object> shared = f.sync(this::b);
                    query.dataFetcher("held", shared);
                }
                """);

        assertThat(fetchers())
                .containsExactly(
                        "GRAPHQL_QUERY Query.anon -> app.W$1#get(java.lang.Object)",
                        "GRAPHQL_QUERY Query.held -> app.W#b(java.lang.Object)",
                        "GRAPHQL_QUERY Query.l -> app.W#wire()$lambda1");
        // The lambda id is the one the core extraction declared
        assertThat(fixture.facts().symbol(COMMIT, dev.joao.skeptic.core.model.SymbolId.of("app.W#wire()$lambda1")))
                .isPresent();
    }

    @Test
    void aComputedFieldNameOrAnUnknownBuilderIsANoteNotAFailure() {
        IndexReport report = index("""
                void wire(int n, TypeRuntimeWiring.Builder unknown) {
                    TypeRuntimeWiring.Builder query = newTypeWiring("Query");
                    query.dataFetcher("field" + n, f.sync(this::a));
                    unknown.dataFetcher("b", f.sync(this::b));
                    query.dataFetcher("kept", f.sync(this::a));
                }
                """);

        assertThat(fetchers()).containsExactly("GRAPHQL_QUERY Query.kept -> app.W#a(java.lang.Object)");
        assertThat(report.error())
                .hasValueSatisfying(note -> assertThat(note)
                        .contains("app/W.java:12: a dataFetcher with a computed field name, not recorded.")
                        .contains("app/W.java:13: no newTypeWiring found for dataFetcher \"b\", not recorded."));
    }
}
