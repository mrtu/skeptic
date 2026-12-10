package dev.joao.skeptic.mcp.nav;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wave M3b review, smaller: what {@code contracts/mcp-tools.json} tells the agent matches what the tools do. Every
 * navigation tool can answer {@code index_busy}, so each says so, {@code tests_for} included, and {@code definition}
 * says what a position is on since APP4-5 and N20-4.
 */
class NavToolDescriptionsTest {
    private final Map<String, JsonNode> tools =
            ToolContract.tools(JsonMapper.builder().build());

    @Test
    void everyNavigationToolSaysABusyIndexIsIndexBusy() {
        for (String name : NavTools.NAV_TOOLS) {
            assertThat(description(name)).as(name).contains("index_busy");
        }
    }

    @Test
    void definitionSaysWhatAPositionIsOn() {
        assertThat(description("definition"))
                .doesNotContain("used or declared at a position")
                .contains("just after a name")
                .contains("not the enclosing method");
    }

    private String description(String tool) {
        return tools.get(tool).path("description").asString();
    }
}
