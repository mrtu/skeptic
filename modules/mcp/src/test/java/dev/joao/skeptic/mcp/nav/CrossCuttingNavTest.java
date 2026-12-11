package dev.joao.skeptic.mcp.nav;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The {@code crossCutting} object of the {@code callers} and {@code paths_to_entry_points} outputs (GRF-2): present for
 * a cross-cutting symbol or a search that stopped at one, absent otherwise, and within the contract's output schemas.
 */
final class CrossCuttingNavTest {
    private final NavFixture f = new NavFixture();
    private final SchemaValidator validator = new SchemaValidator();

    private final CrossCutting wrapper = new CrossCutting(
            NavFixture.RUN,
            CrossCutting.Kind.GRAPHQL_WRAPPER,
            2,
            Set.of(EntryPointKind.GRAPHQL_QUERY),
            List.of(
                    new EntryPointFact(
                            SymbolId.of("io.x.R#a()"),
                            EntryPointKind.GRAPHQL_QUERY,
                            "GraphQL query a",
                            false,
                            Map.of("wrapper", NavFixture.RUN.value())),
                    new EntryPointFact(
                            SymbolId.of("io.x.R#b()"),
                            EntryPointKind.GRAPHQL_QUERY,
                            "GraphQL query b",
                            false,
                            Map.of("wrapper", NavFixture.RUN.value()))),
            "Cross-cutting wrapper: a change to it affects every entry point it wraps (2).");

    private JsonNode call(ToolRegistry registry, String tool, SymbolId symbol) {
        JsonNode out = f.ok(registry.call(f.scopeA, tool, f.symbolArgs(symbol)));
        meetsSchema(tool, out);
        return out;
    }

    @Test
    void pathsOfACrossCuttingSymbolCountItsEntryPointsWithoutReasonsForAnEmptyList() {
        f.stub.crossCutting(NavFixture.RUN, wrapper);
        ToolRegistry registry = f.registry();

        JsonNode out = call(registry, "paths_to_entry_points", NavFixture.RUN);

        assertThat(out.get("paths")).isEmpty();
        assertThat(out.has("emptyReasons")).isFalse();
        assertThat(out.get("note").asString()).contains("affects every entry point it wraps (2)");
        JsonNode marker = out.get("crossCutting");
        assertThat(marker.get("symbol").asString()).isEqualTo(NavFixture.RUN.value());
        assertThat(marker.get("kind").asString()).isEqualTo("graphql_wrapper");
        assertThat(marker.get("wraps").asInt()).isEqualTo(2);
        assertThat(marker.get("wrappedKinds").get(0).asString()).isEqualTo("graphql_query");
        assertThat(marker.get("sample")).hasSize(2);
        assertThat(marker.get("sample").get(0).get("entryPoint").asString()).isEqualTo("GraphQL query a");
        assertThat(marker.get("sample").get(1).get("entrySymbol").asString()).isEqualTo("io.x.R#b()");
    }

    @Test
    void callersOfACrossCuttingSymbolAreListedAndMarked() {
        f.stub.crossCutting(NavFixture.RUN, wrapper);

        JsonNode out = call(f.registry(), "callers", NavFixture.RUN);

        assertThat(out.get("sites")).hasSize(1);
        assertThat(out.get("crossCutting").get("wraps").asInt()).isEqualTo(2);
    }

    @Test
    void pathsThatStoppedAtACrossCuttingSymbolKeepTheirPathsAndNameIt() {
        List<EntryPath> paths =
                f.stub.searchPaths(f.aHead, NavFixture.HELPER, 8).paths();
        f.stub.paths(
                NavFixture.HELPER,
                new PathResult(paths, false, Set.of(EntryPointKind.values()), false, Optional.of(wrapper)));

        JsonNode out = call(f.registry(), "paths_to_entry_points", NavFixture.HELPER);

        assertThat(out.get("paths")).hasSize(1);
        assertThat(out.get("crossCutting").get("symbol").asString()).isEqualTo(NavFixture.RUN.value());
    }

    @Test
    void aSymbolThatIsNotCrossCuttingHasNoMarker() {
        ToolRegistry registry = f.registry();

        assertThat(call(registry, "paths_to_entry_points", NavFixture.HELPER).has("crossCutting"))
                .isFalse();
        assertThat(call(registry, "callers", NavFixture.HELPER).has("crossCutting"))
                .isFalse();
        assertThat(call(registry, "paths_to_entry_points", NavFixture.RUN).has("emptyReasons"))
                .as("an empty answer that is not cross-cutting keeps its reasons")
                .isTrue();
    }

    private void meetsSchema(String name, JsonNode output) {
        assertThat(validator.validate(outputSchema(name), output))
                .as(name + " output " + output)
                .isEmpty();
    }

    private JsonNode outputSchema(String name) {
        for (JsonNode tool : contract().get("tools")) {
            if (tool.get("name").asString().equals(name)) {
                return tool.get("outputSchema");
            }
        }
        throw new AssertionError("no tool " + name);
    }

    /** The repository's contract, not the packaged copy. */
    private JsonNode contract() {
        for (Path dir = Path.of(".").toAbsolutePath().normalize(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("contracts/mcp-tools.json");
            if (Files.exists(candidate)) {
                try {
                    return f.mapper.readTree(Files.readString(candidate));
                } catch (java.io.IOException e) {
                    throw new AssertionError("cannot read " + candidate, e);
                }
            }
        }
        throw new AssertionError("contracts/mcp-tools.json not found");
    }
}
