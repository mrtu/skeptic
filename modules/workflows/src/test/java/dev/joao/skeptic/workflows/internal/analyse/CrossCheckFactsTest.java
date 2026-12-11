package dev.joao.skeptic.workflows.internal.analyse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The GraphQL schema check and the overlay surface check as facts of the head. */
class CrossCheckFactsTest {
    private static final CommitSha HEAD = CommitSha.of("c".repeat(40));
    private static final RepoPath SCHEMA = RepoPath.of("schema/a.graphqls");
    private static final RepoPath CHANGED = RepoPath.of("schema/changed.graphqls");
    private static final RepoPath API = RepoPath.of("src/Api.java");

    @Test
    void theSchemaCheckListsItsMismatchesChangedFilesFirstAndCutsAtFifty() {
        List<EntryPointCheck.CheckedField> fields = new ArrayList<>();
        fields.add(field(EntryPointCheck.Status.MATCHED, "ok", SCHEMA));
        for (int i = 0; i < 55; i++) {
            fields.add(field(EntryPointCheck.Status.NO_RESOLVER, "f" + i, SCHEMA));
        }
        fields.add(field(EntryPointCheck.Status.NO_RESOLVER, "changed", CHANGED));
        fields.add(new EntryPointCheck.CheckedField(
                EntryPointCheck.Status.NO_SCHEMA_FIELD,
                "Query",
                "extra",
                API,
                7,
                Optional.of(SymbolId.of("a.Api#extra()"))));

        Fact fact = CrossCheckFacts.schema(
                        HEAD, IndexAvailability.READY, Optional.of(new EntryPointCheck(2, fields)), Set.of(CHANGED))
                .getFirst();

        assertThat(fact.kind()).isEqualTo(FactKind.ENTRY_POINT_REACHED);
        assertThat(fact.source()).isEqualTo(FactSource.INDEX);
        assertThat(fact.commit()).isEqualTo(HEAD);
        assertThat(fact.title())
                .isEqualTo("GraphQL schema check at the head: 1 root fields matched, 56 schema fields without a"
                        + " resolver, 1 resolvers without a schema field");
        JsonNode payload = payload(fact);
        assertThat(payload.get("check").asString()).isEqualTo("graphql-schema");
        assertThat(payload.get("available").asBoolean()).isTrue();
        assertThat(payload.get("schemaFiles").asInt()).isEqualTo(2);
        assertThat(payload.get("matched").asInt()).isEqualTo(1);
        assertThat(payload.get("withoutResolver")).hasSize(50);
        assertThat(payload.at("/withoutResolver/0/field").asString()).isEqualTo("Query.changed");
        assertThat(payload.at("/withoutResolver/0/at").asString()).isEqualTo("schema/changed.graphqls:3");
        assertThat(payload.at("/withoutResolver/1/field").asString()).isEqualTo("Query.f0");
        assertThat(payload.at("/withoutSchemaField/0/resolver").asString()).isEqualTo("a.Api#extra()");
        assertThat(payload.get("cut").asInt()).isEqualTo(6);
    }

    @Test
    void noSchemaFileIsNoFactAndAnIndexNotReadyIsAFactSayingSo() {
        assertThat(CrossCheckFacts.schema(HEAD, IndexAvailability.READY, Optional.empty(), Set.of()))
                .isEmpty();

        Fact unknown = CrossCheckFacts.schema(HEAD, IndexAvailability.FAILED, Optional.empty(), Set.of())
                .getFirst();
        assertThat(unknown.title()).isEqualTo("GraphQL schema check unknown: the head index is failed");
        assertThat(payload(unknown).get("available").asBoolean()).isFalse();
        assertThat(payload(unknown).get("headIndex").asString()).isEqualTo("FAILED");
        assertThat(payload(unknown).get("check").asString()).isEqualTo("graphql-schema");
    }

    @Test
    void theSurfaceCheckMatchesRoutesAndFieldsAgainstTheEntryPoints() {
        List<OverlaySurface> surfaces = List.of(
                new OverlaySurface.Route("m", Optional.of("get"), "api/a/{x}/", API, 3),
                new OverlaySurface.Route("m", Optional.empty(), "/api/b", API, 4),
                new OverlaySurface.Route("m", Optional.of("POST"), "/api/missing", CHANGED, 5),
                new OverlaySurface.GqlField("m", "Query", "hello", SCHEMA, 6));
        List<EntryPointFact> entries = List.of(
                rest("GET", "/api/a/{id}"),
                rest("DELETE", "/api/b"),
                rest("PUT", "/api/uncovered"),
                new EntryPointFact(
                        SymbolId.of("a.Q#hello()"),
                        EntryPointKind.GRAPHQL_QUERY,
                        "GraphQL query hello",
                        false,
                        Map.of("type", "Query", "field", "hello")));

        Fact fact = CrossCheckFacts.surfaces(
                        HEAD, IndexAvailability.READY, Optional.of(surfaces), entries, Set.of(CHANGED))
                .getFirst();

        assertThat(fact.title())
                .isEqualTo("Overlay surface check at the head: 1 of 4 surfaces without an entry point, 1 entry points"
                        + " without a surface");
        JsonNode payload = payload(fact);
        assertThat(payload.get("check").asString()).isEqualTo("overlay-surfaces");
        assertThat(payload.get("surfaces").asInt()).isEqualTo(4);
        assertThat(payload.get("entryPoints").asInt()).isEqualTo(4);
        assertThat(payload.at("/withoutEntryPoint/0/key").asString()).isEqualTo("POST /api/missing");
        assertThat(payload.at("/withoutEntryPoint/0/file").asString()).isEqualTo(CHANGED.value());
        assertThat(payload.at("/withoutSurface/0/key").asString()).isEqualTo("PUT /api/uncovered");
        assertThat(payload.at("/withoutSurface/0/symbol").asString()).isEqualTo("a.Api#PUT()");
        assertThat(payload.get("cut").asInt()).isZero();
    }

    @Test
    void noOverlayIsNoFactAndAnIndexNotReadyIsAFactSayingSo() {
        assertThat(CrossCheckFacts.surfaces(HEAD, IndexAvailability.READY, Optional.empty(), List.of(), Set.of()))
                .isEmpty();
        Fact unknown = CrossCheckFacts.surfaces(
                        HEAD, IndexAvailability.NOT_INDEXED, Optional.of(List.of()), List.of(), Set.of())
                .getFirst();
        assertThat(unknown.title()).isEqualTo("Overlay surface check unknown: the head index is not indexed");
        assertThat(payload(unknown).get("available").asBoolean()).isFalse();
    }

    @Test
    void aRouteWithoutAVerbMatchesEveryVerb() {
        assertThat(CrossCheckFacts.surface(new OverlaySurface.Route("m", Optional.empty(), "/x", API, 1)))
                .isEqualTo(new dev.joao.skeptic.index.entry.SurfaceCheck.Route("ANY", "/x", API, 1));
        assertThat(CrossCheckFacts.surface(new OverlaySurface.GqlField("m", "T", "f", API, 2)))
                .isEqualTo(new dev.joao.skeptic.index.entry.SurfaceCheck.GqlField("T", "f", API, 2));
    }

    private static EntryPointFact rest(String verb, String path) {
        return new EntryPointFact(
                SymbolId.of("a.Api#" + verb + "()"),
                EntryPointKind.REST,
                verb + " " + path,
                false,
                Map.of("verb", verb, "path", path, "at", "src/Api.java:1"));
    }

    private static EntryPointCheck.CheckedField field(EntryPointCheck.Status status, String name, RepoPath path) {
        return new EntryPointCheck.CheckedField(status, "Query", name, path, 3, Optional.empty());
    }

    private static JsonNode payload(Fact fact) {
        return AnalyseJson.mapper().readTree(fact.payloadJson());
    }
}
