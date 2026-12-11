package dev.joao.skeptic.overlay.read;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code overlay_finding} MCP tool takes the overlay's eight kinds (overlay format §1.7, decision 6), since
 * {@code findings import} rejects a whole file on any other.
 */
class OverlayFindingKindsTest {
    @Test
    void theMcpContractTakesTheOverlaysKinds() throws IOException {
        JsonNode contract = JsonMapper.builder()
                .build()
                .readTree(Files.readString(OverlayFixture.repoRoot().resolve("contracts/mcp-tools.json")));
        JsonNode tool = null;
        for (JsonNode t : contract.path("tools")) {
            if (t.path("name").isString() && t.path("name").stringValue().equals("overlay_finding")) {
                tool = t;
            }
        }
        assertThat(tool).isNotNull();
        List<String> allowed = new ArrayList<>();
        tool.at("/inputSchema/validation/kind/allowedValues").forEach(k -> allowed.add(k.stringValue()));
        assertThat(allowed).isEqualTo(OverlayFinding.KINDS);
        assertThat(tool.at("/inputSchema/properties/kind/description").stringValue())
                .contains(String.join(", ", OverlayFinding.KINDS.subList(0, 7)));
    }

    @Test
    void theKindsAreTheBuildersEight() {
        assertThat(OverlayFinding.KINDS)
                .containsExactly("bug", "security", "reliability", "perf", "drift", "dead-code", "debt", "other");
    }
}
