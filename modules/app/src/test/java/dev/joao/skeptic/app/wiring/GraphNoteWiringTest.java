package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.explain.ExplainProperties;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.mcp.AskRegistries;
import dev.joao.skeptic.app.mcp.ExplainRegistries;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryAskSink;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.ExplainTools;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * {@code submit_graph_note} in the review's tool set (REF-4): served with the {@code graph-notes} flag on, which it is
 * unless set false (FIX-38), and the code index, never without either, and so listed by the review's start-up check
 * exactly when served. Asks and explanations serve it through their own per-job registries, and their start-up checks
 * expect exactly what those registries serve (FIX-38).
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

    /** The Decisions (Q4): on in full reviews by default, FIX-38. */
    @Test
    void theFlagIsOnUnlessSetFalse() {
        assertThat(McpWiring.graphNotes(withFeatures(Map.of()))).isTrue();
        assertThat(McpWiring.graphNotes(withFeatures(Map.of("graph-notes", false))))
                .isFalse();
        assertThat(McpWiring.graphNotes(withFeatures(Map.of("graph-notes", true))))
                .isTrue();
    }

    @Test
    void theToolIsServedAndExpectedOnlyWithTheFlagOnAndTheIndex() {
        McpWiring.Ports on = ports(withFeatures(Map.of()));
        McpWiring.Ports off = ports(withFeatures(Map.of("graph-notes", false)));
        McpWiring.Ports noNavigation = ports(withFeatures(Map.of("navigation", false)));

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

    private static final CommitSha BASE = CommitSha.of("b".repeat(40));
    private static final CommitSha HEAD = CommitSha.of("c".repeat(40));
    private static final AskScope ASK = new AskScope(
            JobId.of("01JDTEST0000000000000000AK"),
            PrNumber.of(101),
            BASE,
            HEAD,
            FindingKey.of("01JDTEST0000000000000000F1"),
            "01JDTEST0000000000000000M1");
    private static final ExplainScope EXPLAIN = new ExplainScope(
            JobId.of("01JDTEST0000000000000000EX"),
            PrNumber.of(101),
            BASE,
            HEAD,
            Map.of("S1", Set.of("com.example.Svc#run()")));

    private static Set<String> named(Set<String> tools) {
        return tools.stream().map(t -> "mcp__skeptic__" + t).collect(Collectors.toUnmodifiableSet());
    }

    private AskRegistries askRegistries(Optional<GraphNoteSink> notes) {
        return new AskWiring()
                .askRegistries(
                        Optional.of(new InMemoryPrSnapshots()),
                        Optional.of(new InMemoryFactsStore()),
                        Optional.of(GIT),
                        Optional.of(GIT),
                        Optional.of(new GraphCodeIntel(facts)),
                        Optional.of(facts),
                        Optional.empty(),
                        notes,
                        new InMemoryAskSink(new UlidGenerator(new MutableClock())),
                        new McpJson());
    }

    private ExplainRegistries explainRegistries(Optional<GraphNoteSink> notes) {
        return new ExplainWiring()
                .explainRegistries(
                        Optional.of(new InMemoryPrSnapshots()),
                        Optional.of(new InMemoryFactsStore()),
                        Optional.of(GIT),
                        Optional.of(GIT),
                        Optional.of(new GraphCodeIntel(facts)),
                        Optional.of(facts),
                        notes,
                        ExplainSink.inMemory(),
                        new McpJson());
    }

    @Test
    void anAskIsServedTheToolThroughItsOwnRegistryAndItsStartUpCheckExpectsIt() throws Exception {
        AskRegistries registries = askRegistries(Optional.of(GraphNoteSink.inMemory()));

        Set<String> served = registries.of(ASK).orElseThrow().listTools();
        assertThat(served).isEqualTo(AskTools.TOOLS_WITH_GRAPH_NOTES).contains(GraphNoteTools.TOOL);
        assertThat(Set.copyOf(AskWiring.settings(withFeatures(Map.of()), 7779).expectedMcpTools()))
                .isEqualTo(named(served));
        // Without the store no registry is served, rather than one its start-up check would refuse
        assertThat(askRegistries(Optional.empty()).of(ASK)).isEmpty();
    }

    @Test
    void anExplanationIsServedTheToolThroughItsOwnRegistryAndItsStartUpCheckExpectsIt() throws Exception {
        ExplainRegistries registries = explainRegistries(Optional.of(GraphNoteSink.inMemory()));

        Set<String> served = registries.of(EXPLAIN).orElseThrow().listTools();
        assertThat(served).isEqualTo(ExplainTools.toolsWithGraphNotes()).contains(GraphNoteTools.TOOL);
        assertThat(Set.copyOf(ExplainWiring.settings(withFeatures(Map.of()), ExplainProperties.none(), 7779)
                        .expectedMcpTools()))
                .isEqualTo(named(served));
        assertThat(explainRegistries(Optional.empty()).of(EXPLAIN)).isEmpty();
    }
}
