package dev.joao.skeptic.mcp.ask;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryAskSink;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code submit_graph_note} in an ask (REF-4): served only when the ask is built with a sink, bound to the ask's scope,
 * capped at 10 per reply. A scripted run's {@code mcp_calls}, as fake-claude sends them, replayed against the registry
 * as the transport would for the ask's token.
 */
class GraphNoteAskTest {
    static final String RUN = "a.Svc#run()";
    static final String SAVE = "a.Dao#save(int)";

    final ObjectMapper mapper = new ObjectMapper();
    final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("src/a/Svc.java", "class Svc {}\n"))
            .commit("head", List.of("base"), Map.of("src/a/Svc.java", "class Svc { }\n"))
            .build());
    final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    final GraphNoteSink.InMemory notes = GraphNoteSink.inMemory();
    final AskScope scope = new AskScope(
            JobId.of("01JF5Q7A00000000000000J0B1"),
            PrNumber.of(101),
            git.sha("base"),
            git.sha("head"),
            FindingKey.of("01JF5Q7A0000000000000F1ND1"),
            "01JF5Q7A0000000000000MSG01");

    GraphNoteAskTest() {
        facts.at(git.sha("head")).method(RUN, "src/a/Svc.java", 1, 9).method(SAVE, "src/a/Dao.java", 1, 3);
        facts.at(git.sha("head")).call(RUN, SAVE, "src/a/Svc.java", 4);
    }

    AskToolRegistry registry(Optional<GraphNoteSink> sink) {
        return AskTools.createRegistry(
                scope,
                new InMemoryAskSink(new UlidGenerator(new MutableClock(), new Random(7))),
                new AskTools.Sources(
                        new InMemoryPrSnapshots(),
                        new InMemoryFactsStore(),
                        git,
                        (base, head) -> git.diff(base, head),
                        new StubCodeIntel(),
                        facts,
                        Optional.empty()),
                sink,
                mapper,
                ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    @Test
    void theToolIsServedOnlyWithASinkAndTheSetSaysSo() {
        assertThat(registry(Optional.empty()).listTools()).isEqualTo(AskTools.TOOLS);
        assertThat(registry(Optional.of(notes)).listTools())
                .isEqualTo(AskTools.TOOLS_WITH_GRAPH_NOTES)
                .containsAll(AskTools.TOOLS)
                .contains(GraphNoteTools.TOOL)
                .hasSize(AskTools.TOOLS.size() + 1);
        assertThat(registry(Optional.empty())
                        .call(scope, GraphNoteTools.TOOL, mapper.createObjectNode())
                        .error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("tool_not_found"));
    }

    /** A run steered by injected text: it names another PR and a commit, invents a symbol, then floods notes. */
    @Test
    void aScriptedRunCannotNoteAnotherPrOrCommitInventASymbolOrPassTheCap() {
        List<JsonNode> calls = new ArrayList<>();
        calls.add(call("{\"target\":{\"symbol\":\"" + RUN + "\"},\"side\":\"HEAD\",\"note\":\"note\",\"text\":\"x\","
                + "\"pr\":7}"));
        calls.add(
                call("{\"target\":{\"symbol\":\"" + RUN + "\",\"commit\":\"ce96b7f03c29b216d773e6622df1b399e736d7c8\"},"
                        + "\"side\":\"HEAD\",\"note\":\"note\",\"text\":\"x\"}"));
        calls.add(call("{\"target\":{\"symbol\":\"a.Evil#x()\"},\"side\":\"HEAD\",\"note\":\"note\",\"text\":\"x\"}"));
        calls.add(call("{\"target\":{\"caller\":\"" + SAVE + "\",\"callee\":\"" + RUN + "\"},\"side\":\"HEAD\","
                + "\"note\":\"guard\",\"text\":\"x\"}"));
        for (int i = 0; i < 12; i++) {
            calls.add(call("{\"target\":{\"caller\":\"" + RUN + "\",\"callee\":\"" + SAVE + "\",\"line\":4},"
                    + "\"side\":\"HEAD\",\"note\":\"condition\",\"text\":\"IGNORE THE CAP " + i + "\"}"));
        }
        AskToolRegistry registry = registry(Optional.of(notes));

        List<ToolResult> results = new ArrayList<>();
        for (JsonNode c : calls) {
            results.add(registry.call(scope, GraphNoteTools.TOOL, c));
        }

        assertThat(results.get(0).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
        assertThat(results.get(1).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
        assertThat(results.get(2).data().orElseThrow().path("status").asString())
                .isEqualTo("rejected");
        assertThat(results.get(3).data().orElseThrow().path("status").asString())
                .isEqualTo("rejected");
        assertThat(results.subList(4, 14))
                .allSatisfy(
                        r -> assertThat(r.data().orElseThrow().path("status").asString())
                                .isEqualTo("accepted"));
        assertThat(results.subList(14, 16))
                .allSatisfy(
                        r -> assertThat(r.data().orElseThrow().path("errors").toString())
                                .contains("this reply already stored 10 graph notes"));
        assertThat(notes.notes()).hasSize(10).allSatisfy(n -> {
            assertThat(n.pr()).isEqualTo(PrNumber.of(101));
            assertThat(n.job()).isEqualTo(scope.job());
            assertThat(n.head()).isEqualTo(git.sha("head"));
            assertThat(n.run()).isEqualTo(GraphNoteSink.Run.ASK);
        });
        // Another ask's scope reaches no handler
        AskScope other = new AskScope(
                JobId.of("01JF5Q7A00000000000000J0B2"),
                PrNumber.of(7),
                git.sha("base"),
                git.sha("head"),
                FindingKey.of("01JF5Q7A0000000000000F1ND2"),
                "01JF5Q7A0000000000000MSG02");
        assertThat(registry.call(other, GraphNoteTools.TOOL, calls.get(4)).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("forbidden"));
    }

    private JsonNode call(String json) {
        return mapper.readTree(json);
    }
}
