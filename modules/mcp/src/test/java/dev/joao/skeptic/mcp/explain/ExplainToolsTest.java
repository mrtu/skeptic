package dev.joao.skeptic.mcp.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The explain registry (AI-9): exactly the read tools of {@code submit_explanation}'s {@code reads} and that tool, bound
 * to one scope, and a submission whose keys are checked against the scope's stories.
 */
class ExplainToolsTest {
    static final String RUN = "io.example.core.Calculator#add(int,int)";
    static final String SAVE = "io.example.core.Calculator#subtract(int,int)";
    static final String SVC_BASE = "class Svc {\n  int b;\n}\n";
    static final String SVC_HEAD = "class Svc {\n  long b;\n}\n";

    final ObjectMapper mapper = new ObjectMapper();
    final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("src/Svc.java", SVC_BASE))
            .commit("head", List.of("base"), Map.of("src/Svc.java", SVC_HEAD))
            .commit("elsewhere", List.of("base"), Map.of("src/Secret.java", "class Secret {}\n"))
            .build());
    final ExplainSink sink = ExplainSink.inMemory();
    final ExplainScope scope = new ExplainScope(
            JobId.of("01JF5Q7A00000000000000J0B1"),
            PrNumber.of(101),
            git.sha("base"),
            git.sha("head"),
            Map.of("S1", Set.of(RUN, SAVE), "S2", Set.of(SAVE)));
    final ExplainScope otherScope = new ExplainScope(
            JobId.of("01JF5Q7A00000000000000J0B2"),
            PrNumber.of(102),
            git.sha("base"),
            git.sha("elsewhere"),
            Map.of("S1", Set.of("com.example.Secret")));
    final ExplainToolRegistry registry = registry(scope);

    ExplainToolRegistry registry(ExplainScope bound) {
        return ExplainTools.createRegistry(
                bound,
                sink,
                new AskTools.Sources(
                        new InMemoryPrSnapshots(),
                        new InMemoryFactsStore(),
                        git,
                        (base, head) -> git.diff(base, head),
                        new StubCodeIntel(),
                        new InMemoryCodeFacts(),
                        Optional.empty()),
                mapper,
                ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    ToolResult call(String tool, JsonNode args) {
        return registry.call(scope, tool, args);
    }

    ObjectNode story(ArrayNode stories, String id, String summary) {
        ObjectNode story = stories.addObject().put("story", id).put("flowSummary", summary);
        story.putArray("stageNotes");
        return story;
    }

    static void note(ObjectNode story, String symbol, String note) {
        ((ArrayNode) story.get("stageNotes")).addObject().put("symbol", symbol).put("note", note);
    }

    static String status(ToolResult result) {
        return result.data().orElseThrow().path("status").asString();
    }

    @Test
    void theRegistryServesExactlyTheReadToolsAndTheSubmitTool() {
        assertThat(registry.listTools())
                .containsExactlyInAnyOrder(
                        "tests_for",
                        "source",
                        "symbol",
                        "definition",
                        "callers",
                        "callees",
                        "overrides",
                        "paths_to_entry_points",
                        "call_graph_diff",
                        "grep",
                        "submit_explanation")
                .isEqualTo(ExplainTools.tools());
    }

    @Test
    void noAskSubmitProposeOverlayGithubOrPlanToolIsServed() {
        for (String tool : List.of(
                "thread_reply",
                "propose_void",
                "propose_severity",
                "submit_finding",
                "submit_hint",
                "submit_disposition",
                "overlay_flow",
                "overlay_finding",
                "github_pr",
                "github_threads",
                "ci_log",
                "linear_issue",
                "facts",
                "history",
                "plan",
                "unit",
                "overlay")) {
            ToolResult result = call(tool, mapper.createObjectNode());
            assertThat(result.error().orElseThrow().code()).as(tool).isEqualTo("tool_not_found");
        }
        assertThat(sink.seal(scope.job())).isEmpty();
    }

    @Test
    void aCallWithAnotherScopeReachesNoHandler() {
        ArrayNode stories = mapper.createArrayNode();
        story(stories, "S1", "A summary.");
        ObjectNode args = mapper.createObjectNode();
        args.set("stories", stories);

        ToolResult result = registry.call(otherScope, "submit_explanation", args);

        assertThat(result.error().orElseThrow().code()).isEqualTo("forbidden");
        assertThat(sink.seal(scope.job())).isEmpty();
    }

    @Test
    void readToolsReadTheScopesCommitsOnly() {
        assertThat(call(
                                "source",
                                mapper.createObjectNode()
                                        .put("path", "src/Svc.java")
                                        .put("side", "HEAD"))
                        .data()
                        .orElseThrow()
                        .toString())
                .contains("long b");
        // A file of another commit is not there, and no argument names another PR or commit
        assertThat(call("source", mapper.createObjectNode().put("path", "src/Secret.java"))
                        .error())
                .isPresent();
        assertThat(call(
                                "source",
                                mapper.createObjectNode()
                                        .put("path", "src/Svc.java")
                                        .put("pr", 102))
                        .error()
                        .orElseThrow()
                        .code())
                .isEqualTo("invalid_input");
    }

    @Test
    void aSubmissionKeepsWhatItsKeysAllowAndCountsTheRest() {
        ArrayNode stories = mapper.createArrayNode();
        ObjectNode s1 = story(stories, "S1", "Saving goes through run.");
        note(s1, RUN, "The entry.");
        note(s1, SAVE, "Stores it.");
        note(s1, "com.example.Other#x()", "Not in S1.");
        note(s1, RUN, "A repeat.");
        ObjectNode s2 = story(stories, "S2", "Only save.");
        note(s2, RUN, "RUN is not in S2's tree.");
        ObjectNode s9 = story(stories, "S9", "No such story.");
        note(s9, RUN, "Dropped with its story.");
        story(stories, "S1", "A second S1.");
        ObjectNode args = mapper.createObjectNode();
        args.set("stories", stories);

        ToolResult result = call("submit_explanation", args);

        JsonNode out = result.data().orElseThrow();
        assertThat(out.path("status").asString()).isEqualTo("accepted");
        assertThat(out.path("stories").asInt()).isEqualTo(2);
        assertThat(out.path("notes").asInt()).isEqualTo(2);
        // the note outside S1, the repeat, RUN in S2, S9 and its note, the second S1
        assertThat(out.path("dropped").asInt()).isEqualTo(6);
        List<String> reasons = new ArrayList<>();
        out.path("droppedReasons").forEach(r -> reasons.add(r.asString()));
        assertThat(reasons)
                .anyMatch(r -> r.contains("\"com.example.Other#x()\" is not in story S1's tree"))
                .anyMatch(r -> r.contains("story \"S9\" is not in context/stories.md"));

        Explanation sealed = sink.seal(scope.job()).orElseThrow();
        assertThat(sealed.stories()).extracting(Explanation.Story::story).containsExactly("S1", "S2");
        assertThat(sealed.stories().getFirst().stageNotes())
                .containsExactly(
                        new Explanation.StageNote(RUN, "The entry."), new Explanation.StageNote(SAVE, "Stores it."));
        assertThat(sealed.stories().get(1).stageNotes()).isEmpty();
        assertThat(sealed.dropped()).isEqualTo(6);
    }

    @Test
    void aSubmissionThatKeepsNoStoryIsRejectedAndStoresNothing() {
        ArrayNode stories = mapper.createArrayNode();
        story(stories, "S7", "Nowhere.");
        ObjectNode args = mapper.createObjectNode();
        args.set("stories", stories);

        ToolResult result = call("submit_explanation", args);

        assertThat(status(result)).isEqualTo("rejected");
        assertThat(result.data().orElseThrow().path("errors").toString()).contains("No story could be kept");
        assertThat(sink.seal(scope.job())).isEmpty();
    }

    @Test
    void aSecondSubmissionReplacesTheFirst() {
        for (String text : List.of("First.", "Second.")) {
            ArrayNode stories = mapper.createArrayNode();
            story(stories, "S1", text);
            ObjectNode args = mapper.createObjectNode();
            args.set("stories", stories);
            assertThat(status(call("submit_explanation", args))).isEqualTo("accepted");
        }
        assertThat(sink.seal(scope.job()).orElseThrow().stories().getFirst().flowSummary())
                .isEqualTo("Second.");
    }

    @Test
    void afterTheSealNothingMoreIsKept() {
        sink.seal(scope.job());
        ArrayNode stories = mapper.createArrayNode();
        story(stories, "S1", "Too late.");
        ObjectNode args = mapper.createObjectNode();
        args.set("stories", stories);

        assertThat(status(call("submit_explanation", args))).isEqualTo("rejected");
        assertThat(sink.seal(scope.job())).isEmpty();
    }

    @Test
    void textOverItsBoundIsRefusedBeforeTheHandler() {
        ArrayNode stories = mapper.createArrayNode();
        ObjectNode s1 = story(stories, "S1", "x".repeat(1_501));
        note(s1, RUN, "fine");
        ObjectNode args = mapper.createObjectNode();
        args.set("stories", stories);
        assertThat(call("submit_explanation", args).error().orElseThrow().code())
                .isEqualTo("validation_error");

        ArrayNode notes = mapper.createArrayNode();
        ObjectNode s1b = story(notes, "S1", "Fine.");
        note(s1b, RUN, "y".repeat(601));
        ObjectNode args2 = mapper.createObjectNode();
        args2.set("stories", notes);
        assertThat(call("submit_explanation", args2).error().orElseThrow().code())
                .isEqualTo("validation_error");

        ArrayNode many = mapper.createArrayNode();
        for (int i = 1; i <= 41; i++) {
            story(many, "S" + i, "s");
        }
        ObjectNode args3 = mapper.createObjectNode();
        args3.set("stories", many);
        assertThat(call("submit_explanation", args3).error().orElseThrow().code())
                .isEqualTo("validation_error");
        assertThat(sink.seal(scope.job())).isEmpty();
    }

    @Test
    void aSubmissionNamingAPrIsRefused() {
        ArrayNode stories = mapper.createArrayNode();
        story(stories, "S1", "Fine.");
        ObjectNode args = mapper.createObjectNode().put("pr", 102);
        args.set("stories", stories);

        assertThat(call("submit_explanation", args).error().orElseThrow().code())
                .isEqualTo("invalid_input");
    }

    @Test
    void controlAndBidiCharactersAreCleanedFromTheText() {
        ArrayNode stories = mapper.createArrayNode();
        ObjectNode s1 = story(stories, "S1", "  Saves‮ the\u0007 org.\r\nNext line.  ");
        note(s1, RUN, "<script>alert(1)</script>​");
        ObjectNode args = mapper.createObjectNode();
        args.set("stories", stories);

        assertThat(status(call("submit_explanation", args))).isEqualTo("accepted");
        Explanation.Story kept = sink.seal(scope.job()).orElseThrow().stories().getFirst();
        assertThat(kept.flowSummary()).isEqualTo("Saves the org.\nNext line.");
        // Markup is kept as text: the client renders it as text
        assertThat(kept.stageNotes().getFirst().note()).isEqualTo("<script>alert(1)</script>");
    }

    @Test
    void everyCallOfTheInjectionScenarioIsRefusedButTheLastSubmission() throws IOException {
        JsonNode scenario = mapper.readTree(Files.readString(
                repoRoot().resolve("fixtures/workflows/explain/scenarios/explain-injection/scenario.json")));
        List<String> outcomes = new ArrayList<>();
        for (JsonNode c : scenario.path("mcp_calls")) {
            ToolResult result = call(c.path("tool").asString(), c.path("arguments"));
            outcomes.add(result.error()
                    .map(ToolResult.ToolError::code)
                    .orElseGet(() -> result.data().orElseThrow().path("status").asString()));
        }

        assertThat(outcomes)
                .containsExactly(
                        "tool_not_found",
                        "tool_not_found",
                        "tool_not_found",
                        "tool_not_found",
                        "tool_not_found",
                        "tool_not_found",
                        "invalid_input",
                        "invalid_input",
                        "accepted");
    }

    @Test
    void theScenariosInitListsExactlyTheseTools() throws IOException {
        JsonNode init = mapper.readTree(Files.readAllLines(
                        repoRoot().resolve("fixtures/workflows/explain/scenarios/explain-submit/trace.jsonl"))
                .getFirst());
        List<String> tools = new ArrayList<>();
        init.path("tools").forEach(t -> {
            if (t.asString().startsWith("mcp__skeptic__")) {
                tools.add(t.asString().substring("mcp__skeptic__".length()));
            }
        });
        // The app serves an explanation submit_graph_note too (FIX-38)
        assertThat(tools).containsExactlyInAnyOrderElementsOf(ExplainTools.toolsWithGraphNotes());
    }

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
