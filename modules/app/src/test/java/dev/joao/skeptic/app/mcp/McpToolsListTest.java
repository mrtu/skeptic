package dev.joao.skeptic.app.mcp;

import static dev.joao.skeptic.app.mcp.McpTestBeans.SCOPE_A;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * {@code tools/list} serves exactly MCP-1's read tools, MCP-3's navigation tools, WF-5's {@code plan} and {@code unit}
 * and MCP-2's submit tools, with the schemas and descriptions of the contract. The overlay proposal tools stay off, and
 * {@code overlay} is served only once the app has an {@code OverlayQuery} (APP-7).
 */
class McpToolsListTest extends McpHttpTests {

    /**
     * The read, navigation, plan and submit tools, in the contract's order, and {@code submit_graph_note}, on in full
     * reviews by default (Q4, FIX-38).
     */
    private static final List<String> TOOLS = List.of(
            "plan",
            "unit",
            "facts",
            "ci_log",
            "history",
            "compile_errors",
            "tests_for",
            "github_pr",
            "github_threads",
            "github_checks",
            "linear_issue",
            "source",
            "symbol",
            "definition",
            "callers",
            "callees",
            "overrides",
            "paths_to_entry_points",
            "call_graph_diff",
            "grep",
            "submit_finding",
            "submit_disposition",
            "submit_hint",
            "submit_graph_note");

    @Test
    void listsExactlyTheReadNavigationPlanAndSubmitTools() {
        JsonNode tools = json(post(token(SCOPE_A), toolsList())).at("/result/tools");

        List<String> names = new ArrayList<>();
        tools.forEach(tool -> names.add(tool.get("name").asString()));
        assertThat(names).containsExactlyElementsOf(TOOLS);
    }

    @Test
    void eachToolCarriesTheContractsDescriptionAndSchemas() throws IOException {
        Map<String, JsonNode> contract = contractTools();
        JsonNode tools = json(post(token(SCOPE_A), toolsList())).at("/result/tools");

        assertThat(tools.size()).isEqualTo(TOOLS.size());
        for (JsonNode tool : tools) {
            String name = tool.get("name").asString();
            JsonNode expected = contract.get(name);
            assertThat(expected).as(name).isNotNull();
            assertThat(tool.propertyNames())
                    .as(name)
                    .containsExactlyInAnyOrder("name", "description", "inputSchema", "outputSchema");
            assertThat(tool.get("description")).as(name).isEqualTo(expected.get("description"));
            assertThat(tool.get("inputSchema")).as(name).isEqualTo(expected.get("inputSchema"));
            assertThat(tool.get("outputSchema")).as(name).isEqualTo(expected.get("outputSchema"));
        }
    }

    @Test
    void theListResultHasTheSdkShape() {
        JsonNode response = json(post(token(SCOPE_A), toolsList()));

        assertThat(response.get("jsonrpc").asString()).isEqualTo("2.0");
        assertThat(response.get("id").asInt()).isEqualTo(1);
        JsonNode result = response.get("result");
        assertThat(result.get("resultType").asString()).isEqualTo("complete");
        assertThat(result.get("cacheScope").asString()).isEqualTo("private");
        assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
                .isEqualTo("skeptic");
    }

    @Test
    void discoveryAdvertisesTheCliProtocolAndTools() {
        JsonNode response = json(post(token(SCOPE_A), request("server-discover-probe-1", "server/discover", args())));

        assertThat(response.get("id").asString()).isEqualTo("server-discover-probe-1");
        JsonNode result = response.get("result");
        assertThat(result.get("supportedVersions")).hasSize(1);
        assertThat(result.get("supportedVersions").get(0).asString()).isEqualTo("2026-07-28");
        assertThat(result.at("/capabilities/tools/listChanged").asBoolean(true)).isFalse();
        assertThat(result.at("/_meta/io.modelcontextprotocol~1serverInfo/name").asString())
                .isEqualTo("skeptic");
    }

    /** The repository's contract, not the packaged copy, so a stale copy fails here. */
    private static Map<String, JsonNode> contractTools() throws IOException {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null && !Files.exists(current.resolve("contracts/mcp-tools.json"))) {
            current = current.getParent();
        }
        assertThat(current).as("contracts/mcp-tools.json").isNotNull();
        JsonNode contract = JSON.readTree(Files.readString(current.resolve("contracts/mcp-tools.json")));
        Map<String, JsonNode> tools = new LinkedHashMap<>();
        contract.get("tools").forEach(tool -> tools.put(tool.get("name").asString(), tool));
        return tools;
    }
}
