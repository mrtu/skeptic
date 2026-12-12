package dev.joao.skeptic.app.api.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.workflows.explain.Explanations;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The explanation the API serves carries REF-4's citations, their dropped count and each stage note's call edge, as
 * the contract's {@code Explanation} allows (FIX-38). An explanation made before refs is served as before.
 */
class ExplanationJsonTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final OpenApiContract CONTRACT = OpenApiContract.get();
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final SymbolId ADD = SymbolId.of("io.example.core.Calculator#add(int,int)");
    private static final SymbolId SUBTRACT = SymbolId.of("io.example.core.Calculator#subtract(int,int)");
    private static final RepoPath CALCULATOR = RepoPath.of("core/src/main/java/io/example/core/Calculator.java");

    private static Explanations.Stored stored(
            List<Explanation.StageNote> notes, List<Explanation.Citation> refs, int refsDropped) {
        return new Explanations.Stored(
                "01JF5Q7A00000000000000EX01",
                PrNumber.of(101),
                HEAD,
                BASE,
                JobId.of("01JF5Q7A00000000000000PA01"),
                Optional.of(JobId.of("01JF5Q7A00000000000000J001")),
                List.of(),
                "claude-opus-5-5",
                "medium",
                Optional.empty(),
                "SUCCEEDED",
                Optional.empty(),
                Optional.empty(),
                0.42,
                10,
                20,
                3,
                List.of(new Explanation.Story("S1", "The flow adds [[1]].", notes)),
                0,
                List.of(),
                Instant.parse("2026-12-11T10:00:00Z"),
                Optional.empty(),
                Optional.empty(),
                refs,
                refsDropped);
    }

    private static JsonNode served(Explanations.Stored stored) {
        String json = JSON.writeValueAsString(ExplanationJson.of(stored, Optional.empty(), List.of()));
        assertThat(CONTRACT.validateSchema("Explanation", json)).isEmpty();
        return JSON.readTree(json);
    }

    @Test
    void refsTheirDroppedCountAndAStageNotesEdgeAreServed() {
        JsonNode served = served(stored(
                List.of(
                        new Explanation.StageNote(
                                ADD.value(),
                                "Calls subtract [[2]].",
                                Optional.of(new Explanation.StageEdge(
                                        SUBTRACT.value(), CALCULATOR.value(), 5, "RESOLVED"))),
                        new Explanation.StageNote(SUBTRACT.value(), "New.")),
                List.of(
                        new Explanation.Citation(1, CodeRef.symbol(HEAD, Side.HEAD, SUBTRACT)),
                        new Explanation.Citation(2, CodeRef.lines(HEAD, Side.HEAD, CALCULATOR, LineRange.of(4, 6)))),
                3));

        assertThat(served.get("refsDropped").asInt()).isEqualTo(3);
        JsonNode refs = served.get("refs");
        assertThat(refs).hasSize(2);
        assertThat(refs.get(0).get("n").asInt()).isEqualTo(1);
        assertThat(refs.get(0).get("ref").get("symbol").asString()).isEqualTo(SUBTRACT.value());
        assertThat(refs.get(0).get("ref").get("commit").asString()).isEqualTo(HEAD.hex());
        assertThat(refs.get(0).get("ref").has("path")).isFalse();
        assertThat(refs.get(1).get("ref").get("path").asString()).isEqualTo(CALCULATOR.value());
        assertThat(refs.get(1).get("ref").get("lines").get("end").asInt()).isEqualTo(6);
        assertThat(refs.get(1).get("ref").get("text").asString())
                .isEqualTo(CodeRef.lines(HEAD, Side.HEAD, CALCULATOR, LineRange.of(4, 6))
                        .toString());

        JsonNode notes = served.get("stories").get(0).get("stageNotes");
        JsonNode edge = notes.get(0).get("edge");
        assertThat(edge.get("callee").asString()).isEqualTo(SUBTRACT.value());
        assertThat(edge.get("path").asString()).isEqualTo(CALCULATOR.value());
        assertThat(edge.get("line").asInt()).isEqualTo(5);
        assertThat(edge.get("confidence").asString()).isEqualTo("RESOLVED");
        assertThat(notes.get(1).has("edge")).isFalse();
    }

    @Test
    void anExplanationMadeBeforeRefsHasNoneAndNothingDropped() {
        JsonNode served = served(stored(List.of(new Explanation.StageNote(ADD.value(), "Adds.")), List.of(), 0));

        assertThat(served.get("refs")).isEmpty();
        assertThat(served.get("refsDropped").asInt()).isZero();
        assertThat(served.get("stories").get(0).get("stageNotes").get(0).has("edge"))
                .isFalse();
    }
}
