package dev.joao.skeptic.index.entry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.SurfaceCheck.GqlField;
import dev.joao.skeptic.index.entry.SurfaceCheck.Mismatch;
import dev.joao.skeptic.index.entry.SurfaceCheck.Problem;
import dev.joao.skeptic.index.entry.SurfaceCheck.Route;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SurfaceCheckTest {

    private static final RepoPath OVERLAY = RepoPath.of("overlay/module.yaml");

    private static EntryPointFact rest(String verb, String path, String at) {
        return new EntryPointFact(
                SymbolId.of("a.C#m()"),
                EntryPointKind.REST,
                verb + " " + path,
                false,
                Map.of(EntryDetail.VERB, verb, EntryDetail.PATH, path, EntryDetail.AT, at));
    }

    private static EntryPointFact gql(EntryPointKind kind, String type, String field, String at) {
        return new EntryPointFact(
                SymbolId.of("a.W#" + field + "()"),
                kind,
                "GraphQL " + type + "." + field,
                false,
                Map.of(EntryDetail.TYPE, type, EntryDetail.FIELD, field, EntryDetail.AT, at));
    }

    @Test
    void aRouteMatchesTheRestEntryPointWithTheSamePathAndVerb() {
        List<Mismatch> mismatches = SurfaceCheck.check(
                List.of(
                        new Route("post", "api/experiments/{experimentId}/", OVERLAY, 3),
                        new Route("GET", "/api//all", OVERLAY, 4),
                        new Route("*", "/api/star", OVERLAY, 5)),
                List.of(
                        rest("POST", "/api/experiments/{id}", "a/C.java:10"),
                        rest("ANY", "/api/all", "a/C.java:11"),
                        rest("DELETE", "/api/star", "a/C.java:12")));

        assertThat(mismatches).isEmpty();
    }

    @Test
    void aRouteWithoutAnEndpointAndAnEndpointWithoutARouteAreMismatches() {
        EntryPointFact undocumented = rest("GET", "/api/experiments", "a/C.java:20");

        List<Mismatch> mismatches = SurfaceCheck.check(
                List.of(new Route("POST", "/api/experiments", OVERLAY, 7)),
                List.of(undocumented, gql(EntryPointKind.GRAPHQL_QUERY, "Query", "q", "a/W.java:1")));

        assertThat(mismatches)
                .extracting(Mismatch::problem, Mismatch::key, Mismatch::at)
                .containsExactly(
                        tuple(Problem.NO_ENTRY_POINT, "POST /api/experiments", "overlay/module.yaml:7"),
                        tuple(Problem.NO_SURFACE, "GET /api/experiments", "a/C.java:20"));
        assertThat(mismatches.get(0).surface()).isPresent();
        assertThat(mismatches.get(1).entryPoint()).contains(undocumented);
    }

    @Test
    void aGqlFieldMatchesAGraphQlEntryPointOfAnyKindWithTheSameTypeAndField() {
        List<Mismatch> mismatches = SurfaceCheck.check(
                List.of(
                        new GqlField("Query", "experiment", OVERLAY, 1),
                        new GqlField("Mutation", "update", OVERLAY, 2),
                        new GqlField("Experiment", "org", OVERLAY, 3)),
                List.of(
                        gql(EntryPointKind.GRAPHQL_QUERY, "Query", "experiment", "a/W.java:1"),
                        gql(EntryPointKind.GRAPHQL_MUTATION, "Mutation", "update", "a/W.java:2"),
                        gql(EntryPointKind.GRAPHQL_FIELD, "Experiment", "org", "a/W.java:3"),
                        rest("GET", "/x", "a/C.java:1")));

        assertThat(mismatches).isEmpty();
    }

    @Test
    void aGqlFieldWithoutAFetcherAndAFetcherOfACoveredTypeWithoutASurfaceAreMismatches() {
        List<Mismatch> mismatches = SurfaceCheck.check(
                List.of(new GqlField("Query", "gone", OVERLAY, 9)),
                List.of(
                        gql(EntryPointKind.GRAPHQL_QUERY, "Query", "added", "a/W.java:4"),
                        // No gql-field surface has type Experiment, so its fields are not expected to have one
                        gql(EntryPointKind.GRAPHQL_FIELD, "Experiment", "org", "a/W.java:5"),
                        // Same type and field under a kind that is not GraphQL never matches
                        new EntryPointFact(
                                SymbolId.of("a.M#main(java.lang.String[])"),
                                EntryPointKind.MAIN,
                                "Main M",
                                false,
                                Map.of(EntryDetail.TYPE, "Query", EntryDetail.FIELD, "gone"))));

        assertThat(mismatches)
                .extracting(Mismatch::problem, Mismatch::key, Mismatch::at)
                .containsExactly(
                        tuple(Problem.NO_ENTRY_POINT, "Query.gone", "overlay/module.yaml:9"),
                        tuple(Problem.NO_SURFACE, "Query.added", "a/W.java:4"));
    }

    @Test
    void pathsNormaliseSlashesAndPathVariableNames() {
        assertThat(SurfaceCheck.normalisePath("api/{a}//b/")).isEqualTo("/api/{}/b");
        assertThat(SurfaceCheck.normalisePath("")).isEqualTo("/");
        assertThat(SurfaceCheck.normalisePath("/")).isEqualTo("/");
    }
}
