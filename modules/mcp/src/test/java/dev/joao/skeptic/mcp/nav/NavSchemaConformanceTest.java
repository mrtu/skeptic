package dev.joao.skeptic.mcp.nav;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The navigation tools against {@code contracts/mcp-tools.json}: registered schemas equal the contract, every output
 * validates against its output schema, and inputs outside the contract are refused before a handler runs.
 */
final class NavSchemaConformanceTest {
    private final NavFixture f = new NavFixture();
    private final SchemaValidator validator = new SchemaValidator();
    private final JsonNode contract = loadContract(f.mapper);

    private JsonNode tool(String name) {
        for (JsonNode tool : contract.get("tools")) {
            if (tool.get("name").asString().equals(name)) {
                return tool;
            }
        }
        throw new AssertionError("no tool " + name);
    }

    @Test
    void theNavigationToolsAreRegisteredWithTheContractSchemas() {
        ToolRegistry registry = f.registry();

        assertThat(registry.listTools()).containsAll(NavTools.NAV_TOOLS);
        for (String name : NavTools.NAV_TOOLS) {
            assertThat(registry.getInputSchema(name))
                    .as(name)
                    .contains(tool(name).get("inputSchema"));
            assertThat(registry.getOutputSchema(name))
                    .as(name)
                    .contains(tool(name).get("outputSchema"));
        }
        Set<String> contractNames = new HashSet<>();
        contract.get("tools").forEach(t -> contractNames.add(t.get("name").asString()));
        assertThat(contractNames).containsAll(NavTools.NAV_TOOLS).containsAll(NavTools.PENDING_TOOLS);
    }

    @Test
    void everyOutputMeetsItsSchema() {
        ToolRegistry registry = f.registry();
        List<String> checked = new ArrayList<>();
        for (Map.Entry<String, ObjectNode> sample : f.sampleArgs().entrySet()) {
            for (String side : List.of("HEAD", "BASE")) {
                ObjectNode args = sample.getValue().deepCopy();
                if (tool(sample.getKey()).at("/inputSchema/properties/side").isObject()) {
                    args.put("side", side);
                }
                ToolResult result = registry.call(f.scopeA, sample.getKey(), args);
                if (result.isSuccess()) {
                    meetsSchema(sample.getKey(), result.data().orElseThrow());
                    checked.add(sample.getKey());
                }
            }
        }
        assertThat(checked).containsAll(NavTools.NAV_TOOLS);
    }

    @Test
    void emptyTruncatedAndByNameOutputsMeetTheirSchemas() {
        f.stub.callers(NavFixture.RUN, new CallerResult(List.of(), true));
        ToolRegistry registry = f.registry();
        meetsSchema("callers", f.ok(registry.call(f.scopeA, "callers", f.symbolArgs(NavFixture.RUN))));
        meetsSchema(
                "paths_to_entry_points",
                f.ok(registry.call(f.scopeA, "paths_to_entry_points", f.symbolArgs(NavFixture.RUN))));
        meetsSchema("callees", f.ok(registry.call(f.scopeA, "callees", f.symbolArgs(NavFixture.HELPER))));
        meetsSchema(
                "definition",
                f.ok(registry.call(
                        f.scopeA,
                        "definition",
                        f.args()
                                .put("path", NavFixture.CONTROLLER)
                                .put("line", 7)
                                .put("col", 11))));
        meetsSchema(
                "tests_for", f.ok(registry.call(f.scopeA, "tests_for", f.args().put("path", "README.md"))));
        f.facts.state(f.aHead, Optional.empty());
        meetsSchema("tests_for", f.ok(registry.call(f.scopeA, "tests_for", f.symbolArgs(NavFixture.HELPER))));
    }

    @Test
    void anOutputCutByTheBudgetMeetsItsSchemaAndIsMarkedTruncated() {
        List<CallSite> many = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            many.add(new CallSite(
                    SymbolId.of("io.x.Caller" + i + "#call()"),
                    NavFixture.RUN,
                    RepoPath.of("src/main/java/io/x/Caller" + i + ".java"),
                    i + 1,
                    dev.joao.skeptic.core.code.ReferenceKind.CALL,
                    Confidence.NAME,
                    Optional.empty(),
                    1));
        }
        f.stub.callers(NavFixture.RUN, many);
        ToolRegistry registry = f.registry(false, ReadTools.MIN_OUTPUT_BUDGET_BYTES);

        JsonNode out = f.ok(registry.call(f.scopeA, "callers", f.symbolArgs(NavFixture.RUN)));

        meetsSchema("callers", out);
        assertThat(out.get("sites").size()).isLessThan(400);
        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.has("_trimmed")).isTrue();
    }

    @Test
    void inputsOutsideTheContractAreRefusedBeforeAHandlerRuns() {
        ToolRegistry registry = f.registry();
        record Bad(String tool, ObjectNode args, String code) {}
        List<Bad> bad = List.of(
                new Bad("callers", f.symbolArgs(NavFixture.RUN).put("depth", 9), "validation_error"),
                new Bad("callers", f.symbolArgs(NavFixture.RUN).put("depth", 0), "validation_error"),
                new Bad("callers", f.symbolArgs(NavFixture.RUN).put("side", "head"), "validation_error"),
                new Bad("callers", f.args(), "invalid_input"),
                new Bad("callers", f.symbolArgs(NavFixture.RUN).put("commit", f.bHead.hex()), "invalid_input"),
                new Bad("callers", f.args().put("symbol", "x".repeat(2049)), "validation_error"),
                new Bad("paths_to_entry_points", f.symbolArgs(NavFixture.RUN).put("maxDepth", 13), "validation_error"),
                new Bad("symbol", f.args().put("query", "a"), "validation_error"),
                new Bad("symbol", f.args().put("query", "ab").put("limit", 51), "validation_error"),
                new Bad("symbol", f.args().put("query", "x".repeat(513)), "validation_error"),
                new Bad(
                        "definition",
                        f.args().put("path", "a.java").put("line", 0).put("col", 1),
                        "validation_error"),
                new Bad("definition", f.args().put("path", "a.java").put("line", 1), "invalid_input"),
                new Bad("call_graph_diff", f.args().put("base", f.bBase.hex()), "invalid_input"),
                new Bad("compile_errors", f.args().put("path", "x".repeat(1025)), "validation_error"),
                new Bad("tests_for", f.args(), "validation_error"),
                new Bad("tests_for", f.symbolArgs(NavFixture.RUN).put("path", "a.java"), "validation_error"),
                new Bad("tests_for", f.symbolArgs(NavFixture.RUN).put("side", "BASE"), "invalid_input"));
        for (Bad b : bad) {
            ToolResult result = registry.call(f.scopeA, b.tool(), b.args());
            assertThat(result.error().map(ToolResult.ToolError::code))
                    .as(b.tool() + " " + b.args())
                    .contains(b.code());
        }
        assertThat(f.intel.seen).isEmpty();
    }

    @Test
    void theToolsWaitingForM4AreOffByDefaultAndAnswerNotAvailableWhenOn() {
        assertThat(f.registry().listTools()).doesNotContainAnyElementsOf(NavTools.PENDING_TOOLS);

        ToolRegistry on = f.registry(true, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
        assertThat(on.listTools()).containsAll(NavTools.PENDING_TOOLS);
        Map<String, ObjectNode> args = Map.of(
                "plan", f.args(),
                "unit", f.args().put("id", "U1"),
                "overlay", f.args().put("module", "polymon"));
        for (String name : NavTools.PENDING_TOOLS) {
            assertThat(on.getInputSchema(name)).contains(tool(name).get("inputSchema"));
            ToolResult.ToolError e =
                    on.call(f.scopeA, name, args.get(name)).error().orElseThrow();
            assertThat(e.code()).as(name).isEqualTo("not_available");
            assertThat(e.message()).as(name).contains(name).contains("not available yet");
        }
        assertThat(f.intel.seen).isEmpty();
        assertThat(f.facts.seen).isEmpty();
    }

    private void meetsSchema(String name, JsonNode output) {
        Optional<String> error = validator.validate(tool(name).get("outputSchema"), output);
        assertThat(error).as(name + " output " + output).isEmpty();
    }

    /** The repository's contract, not the packaged copy, so a stale copy fails this test. */
    private static JsonNode loadContract(ObjectMapper mapper) {
        for (Path dir = Path.of(".").toAbsolutePath().normalize(); dir != null; dir = dir.getParent()) {
            Path candidate = dir.resolve("contracts/mcp-tools.json");
            if (Files.exists(candidate)) {
                try {
                    return mapper.readTree(Files.readString(candidate));
                } catch (java.io.IOException e) {
                    throw new AssertionError("cannot read " + candidate, e);
                }
            }
        }
        throw new AssertionError(
                "contracts/mcp-tools.json not found above " + Path.of(".").toAbsolutePath());
    }
}
