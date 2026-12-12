package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * {@code submit_graph_note} in the review's tool set (REF-4): served with the {@code graph-notes} flag on and the code
 * index, never without either, and so listed by the review's start-up check exactly when served.
 */
class GraphNoteWiringTest {
    private static final InMemoryGit GIT = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("a.txt", "a\n"))
            .commit("head", List.of("base"), Map.of("a.txt", "b\n"))
            .build());

    private final InMemoryCodeFacts facts = new InMemoryCodeFacts();

    private static SkepticProperties withFeatures(Map<String, Boolean> features) {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        return new SkepticProperties(
                tmp,
                tmp.resolve("runs"),
                tmp.resolve("skill"),
                tmp.resolve("corpus"),
                tmp.resolve("netspring"),
                java.math.BigDecimal.ONE,
                features,
                new SkepticProperties.Security("default-src 'self'"));
    }

    private McpWiring.Ports ports(SkepticProperties properties) {
        return new McpWiring()
                .mcpPorts(
                        properties,
                        Optional.of(new InMemoryPrSnapshots()),
                        Optional.of(new InMemoryFactsStore()),
                        Optional.of(GIT),
                        Optional.of(new InMemoryFindings(GIT, GIT, new UlidGenerator(new MutableClock()))),
                        Optional.of(GIT),
                        Optional.of(new RejectingProposalSink()),
                        Optional.of(new GraphCodeIntel(facts)),
                        Optional.of(facts),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.of(GraphNoteSink.inMemory()));
    }

    @Test
    void theFlagIsOffUnlessSetTrue() {
        assertThat(McpWiring.graphNotes(withFeatures(Map.of()))).isFalse();
        assertThat(McpWiring.graphNotes(withFeatures(Map.of("graph-notes", false))))
                .isFalse();
        assertThat(McpWiring.graphNotes(withFeatures(Map.of("graph-notes", true))))
                .isTrue();
    }

    @Test
    void theToolIsServedAndExpectedOnlyWithTheFlagOnAndTheIndex() {
        McpWiring.Ports on = ports(withFeatures(Map.of("graph-notes", true)));
        McpWiring.Ports off = ports(withFeatures(Map.of()));
        McpWiring.Ports noNavigation = ports(withFeatures(Map.of("graph-notes", true, "navigation", false)));

        assertThat(on.graphNotes()).isPresent();
        assertThat(off.graphNotes()).isEmpty();
        assertThat(McpWiring.tools(on, new McpJson()).orElseThrow().listTools()).contains(GraphNoteTools.TOOL);
        assertThat(ReviewWiring.serverTools(on, new McpJson())).contains("mcp__skeptic__submit_graph_note");
        assertThat(McpWiring.tools(off, new McpJson()).orElseThrow().listTools())
                .doesNotContain(GraphNoteTools.TOOL);
        assertThat(ReviewWiring.serverTools(off, new McpJson())).doesNotContain("mcp__skeptic__submit_graph_note");
        assertThat(McpWiring.tools(noNavigation, new McpJson()).orElseThrow().listTools())
                .doesNotContain(GraphNoteTools.TOOL);
    }
}
