package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.NewEntryPointDetector;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class NewEntryPointDetectorTest {
    private static final String PATH = "src/a/Gql.java";

    private static Pr pr() {
        Pr pr = Pr.of(
                Map.of(PATH, src("package a;", "class Gql {", "    int a;", "}")),
                Map.of(PATH, src("package a;", "class Gql {", "    int b;", "}")));
        pr.base().symbol(Pr.type("a.Gql", PATH, 2, 4));
        pr.head()
                .symbol(Pr.type("a.Gql", PATH, 2, 4))
                .symbol(Pr.method("a.Gql#update()", PATH, 3, 3, "Object update()"));
        return pr;
    }

    private static EntryPointFact graphql(String symbol, EntryPointKind kind, String type, String field) {
        return new EntryPointFact(
                SymbolId.of(symbol),
                kind,
                "GraphQL " + type + "." + field,
                false,
                Map.of("type", type, "field", field));
    }

    @Test
    void aGraphqlFieldOnlyTheHeadServesIsASignal() {
        Pr pr = pr();
        pr.base().entryPoint(graphql("a.Gql#experiment()", EntryPointKind.GRAPHQL_QUERY, "Query", "experiment"));
        pr.head()
                .entryPoint(graphql("a.Gql#experiment()", EntryPointKind.GRAPHQL_QUERY, "Query", "experiment"))
                .entryPoint(graphql("a.Gql#update()", EntryPointKind.GRAPHQL_MUTATION, "Mutation", "update"));

        assertThat(pr.signals(new NewEntryPointDetector())).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("new-entry-point");
            assertThat(s.symbol()).contains(SymbolId.of("a.Gql#update()"));
            assertThat(s.path()).contains(RepoPath.of(PATH));
            assertThat(s.line()).isEqualTo(OptionalInt.of(3));
            assertThat(s.message()).contains("\"GraphQL Mutation.update\"").contains("graphql mutation");
        });
    }

    @Test
    void aFieldWhoseResolverMovedIsNotNew() {
        Pr pr = pr();
        pr.base().entryPoint(graphql("a.Gql#experiment()", EntryPointKind.GRAPHQL_QUERY, "Query", "experiment"));
        pr.head().entryPoint(graphql("a.Other#experiment()", EntryPointKind.GRAPHQL_QUERY, "Query", "experiment"));

        assertThat(pr.signals(new NewEntryPointDetector())).isEmpty();
    }

    @Test
    void restIsMatchedByVerbAndPath() {
        Pr pr = pr();
        EntryPointFact get = new EntryPointFact(
                SymbolId.of("a.Api#get()"), EntryPointKind.REST, "GET /x", false, Map.of("verb", "GET", "path", "/x"));
        EntryPointFact moved = new EntryPointFact(
                SymbolId.of("a.Api2#get()"), EntryPointKind.REST, "GET /x", false, Map.of("verb", "GET", "path", "/x"));
        EntryPointFact post = new EntryPointFact(
                SymbolId.of("a.Api2#post()"),
                EntryPointKind.REST,
                "POST /x",
                false,
                Map.of("verb", "POST", "path", "/x"));
        pr.base().entryPoint(get);
        pr.head().entryPoint(moved).entryPoint(post);

        assertThat(pr.signals(new NewEntryPointDetector()))
                .singleElement()
                .satisfies(s -> assertThat(s.message()).contains("\"POST /x\""));
    }

    @Test
    void aNewTestIsNotAnEntryPointHere() {
        Pr pr = pr();
        pr.head().entryPoint("a.GqlTest#works()", EntryPointKind.TEST, "Test GqlTest#works");

        assertThat(pr.signals(new NewEntryPointDetector())).isEmpty();
    }

    @Test
    void manyOfAKindTheMergeBaseLacksReadAsAnIndexDifference() {
        Pr pr = pr();
        for (int i = 0; i <= 20; i++) {
            pr.head().entryPoint("a.F" + i + "#doFilter()", EntryPointKind.SERVLET_FILTER, "Filter F" + i);
        }

        SignalReport report = pr.run(new NewEntryPointDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("new-entry-point").orElseThrow().notes())
                .singleElement()
                .asString()
                .contains("21 SERVLET_FILTER");
    }

    @Test
    void withoutTheMergeBaseIndexItIsSkipped() {
        Pr pr = Pr.of(Map.of(PATH, "class A {}\n"), Map.of(PATH, "class A { }\n"));
        pr.head().entryPoint("a.Gql#update()", EntryPointKind.GRAPHQL_MUTATION, "GraphQL mutation update");

        SignalReport report = pr.run(new NewEntryPointDetector());

        assertThat(report.signals()).isEmpty();
        assertThat(report.outcome("new-entry-point").orElseThrow().status()).isEqualTo(DetectorOutcome.Status.SKIPPED);
    }
}
