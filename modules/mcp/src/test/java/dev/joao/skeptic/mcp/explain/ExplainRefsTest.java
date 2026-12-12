package dev.joao.skeptic.mcp.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolResult;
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
 * REF-4's additions to {@code submit_explanation}: an {@code edge} on a stage note and structured {@code refs} cited as
 * {@code [[n]]}, each checked against the index and the files at the pinned commits, Skeptic building what it keeps
 * and dropping and counting the rest. The old shape works as before. And {@code submit_graph_note} in an explanation.
 */
class ExplainRefsTest {
    static final String RUN = "a.Svc#run(boolean)";
    static final String SAVE = "a.Dao#save(int)";
    static final String SVC = "src/a/Svc.java";
    static final String SVC_TEXT = "line\n".repeat(30);

    final ObjectMapper mapper = new ObjectMapper();
    final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of(SVC, "line\n".repeat(12)))
            .commit("head", List.of("base"), Map.of(SVC, SVC_TEXT, "src/a/New.java", "class New {}\n"))
            .build());
    final CommitSha head = git.sha("head");
    final CommitSha base = git.sha("base");
    final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    final ExplainSink sink = ExplainSink.inMemory();
    final ExplainScope scope = new ExplainScope(
            JobId.of("01JF5Q7A00000000000000J0B1"), PrNumber.of(101), base, head, Map.of("S1", Set.of(RUN, SAVE)));

    ExplainRefsTest() {
        facts.at(head)
                .method(RUN, SVC, 10, 20)
                .method(SAVE, "src/a/Dao.java", 3, 5)
                .call(RUN, SAVE, SVC, 14);
        facts.at(base).method(RUN, SVC, 2, 8);
    }

    AskTools.Sources sources(InMemoryCodeFacts index) {
        return new AskTools.Sources(
                new InMemoryPrSnapshots(),
                new InMemoryFactsStore(),
                git,
                (b, h) -> git.diff(b, h),
                new StubCodeIntel(),
                index,
                Optional.empty());
    }

    ExplainToolRegistry registry() {
        return ExplainTools.createRegistry(scope, sink, sources(facts), mapper, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    ObjectNode submission(ArrayNode refs) {
        ObjectNode args = mapper.createObjectNode();
        ObjectNode story =
                args.putArray("stories").addObject().put("story", "S1").put("flowSummary", "Run saves [[1]].");
        ArrayNode notes = story.putArray("stageNotes");
        notes.addObject().put("symbol", RUN).put("note", "Calls save [[2]].");
        notes.addObject().put("symbol", SAVE).put("note", "Stores it.");
        if (refs != null) {
            args.set("refs", refs);
        }
        return args;
    }

    ObjectNode edge(ObjectNode args, int note, String callee, Integer line) {
        ObjectNode edge =
                ((ObjectNode) args.path("stories").get(0).path("stageNotes").get(note)).putObject("edge");
        edge.put("callee", callee);
        if (line != null) {
            edge.put("line", line);
        }
        return args;
    }

    ToolResult submit(JsonNode args) {
        return registry().call(scope, ExplainTools.SUBMIT, args);
    }

    static JsonNode out(ToolResult result) {
        return result.data().orElseThrow(() -> new AssertionError("an error: " + result.error()));
    }

    Explanation sealed() {
        return sink.seal(scope.job()).orElseThrow();
    }

    static List<String> reasons(ToolResult result) {
        List<String> out = new ArrayList<>();
        out(result).path("droppedReasons").forEach(r -> out.add(r.asString()));
        return out;
    }

    @Test
    void theOldShapeWorksAsBeforeWithNoRefs() {
        ToolResult result = submit(submission(null));

        assertThat(out(result).path("status").asString()).isEqualTo("accepted");
        assertThat(out(result).path("refs").asInt()).isZero();
        assertThat(out(result).path("refsDropped").asInt()).isZero();
        Explanation e = sealed();
        assertThat(e.refs()).isEmpty();
        assertThat(e.stories().getFirst().stageNotes())
                .containsExactly(
                        new Explanation.StageNote(RUN, "Calls save [[2]]."),
                        new Explanation.StageNote(SAVE, "Stores it."));
    }

    @Test
    void anEdgeTheIndexHasIsKeptAsItHasIt() {
        submit(edge(submission(null), 0, SAVE, 14));

        assertThat(sealed().stories().getFirst().stageNotes().getFirst().edge())
                .contains(new Explanation.StageEdge(SAVE, SVC, 14, "RESOLVED"));
    }

    @Test
    void anEdgeThatDoesNotResolveIsDroppedAndCountedAndItsNoteKeptOnTheSymbol() {
        ToolResult missing = submit(edge(submission(null), 1, RUN, null));

        assertThat(out(missing).path("refsDropped").asInt()).isEqualTo(1);
        assertThat(out(missing).path("notes").asInt()).isEqualTo(2);
        assertThat(reasons(missing)).anyMatch(r -> r.contains("the edge of \"a.Dao#save(int)\" was dropped"));

        ToolResult outside = submit(edge(submission(null), 0, SAVE, 25));
        assertThat(out(outside).path("refsDropped").asInt()).isEqualTo(1);
        assertThat(reasons(outside)).anyMatch(r -> r.contains("line 25 is outside"));
        assertThat(sealed().stories().getFirst().stageNotes())
                .containsExactly(
                        new Explanation.StageNote(RUN, "Calls save [[2]]."),
                        new Explanation.StageNote(SAVE, "Stores it."));
    }

    @Test
    void eachFormOfRefIsBuiltBySkepticFromTheIndexAndTheFiles() {
        ArrayNode refs = mapper.createArrayNode();
        refs.addObject().put("symbol", SAVE);
        refs.addObject().put("path", SVC).put("start", 14).put("end", 16);
        refs.addObject().put("caller", RUN).put("callee", SAVE);
        refs.addObject().put("path", SVC).put("start", 2).put("end", 3).put("side", "BASE");
        refs.addObject().put("symbol", RUN).put("side", "BASE");

        ToolResult result = submit(submission(refs));

        assertThat(out(result).path("refs").asInt()).isEqualTo(5);
        assertThat(out(result).path("refsDropped").asInt()).isZero();
        assertThat(sealed().refs())
                .containsExactly(
                        new Explanation.Citation(
                                1,
                                CodeRef.declaration(
                                        head,
                                        Side.HEAD,
                                        SymbolId.of(SAVE),
                                        RepoPath.of("src/a/Dao.java"),
                                        LineRange.of(3, 5))),
                        new Explanation.Citation(
                                2, CodeRef.lines(head, Side.HEAD, RepoPath.of(SVC), LineRange.of(14, 16))),
                        new Explanation.Citation(
                                3,
                                CodeRef.call(
                                        head,
                                        Side.HEAD,
                                        SymbolId.of(RUN),
                                        SymbolId.of(SAVE),
                                        RepoPath.of(SVC),
                                        LineRange.line(14))),
                        new Explanation.Citation(
                                4, CodeRef.lines(base, Side.BASE, RepoPath.of(SVC), LineRange.of(2, 3))),
                        new Explanation.Citation(
                                5,
                                CodeRef.declaration(
                                        base, Side.BASE, SymbolId.of(RUN), RepoPath.of(SVC), LineRange.of(2, 8))));
    }

    @Test
    void aRefThatDoesNotResolveIsDroppedCountedAndLeavesItsNumberUnused() {
        ArrayNode refs = mapper.createArrayNode();
        refs.addObject().put("symbol", SAVE);
        refs.addObject().put("symbol", "a.Gone#x()");
        refs.addObject().put("path", SVC).put("start", 29).put("end", 31);
        refs.addObject().put("path", "src/a/Missing.java").put("start", 1).put("end", 1);
        refs.addObject().put("path", "../../etc/passwd").put("start", 1).put("end", 1);
        refs.addObject().put("caller", SAVE).put("callee", RUN);
        refs.addObject().put("symbol", RUN).put("path", SVC).put("start", 1).put("end", 1);
        refs.addObject().put("caller", RUN);
        refs.addObject()
                .put("path", "src/a/New.java")
                .put("start", 1)
                .put("end", 1)
                .put("side", "BASE");
        refs.addObject().put("path", SVC).put("start", 1).put("end", 5001);
        refs.addObject().put("path", SVC).put("start", 5).put("end", 4);
        refs.addObject().put("path", SVC).put("start", 30).put("end", 30);

        ToolResult result = submit(submission(refs));

        assertThat(out(result).path("status").asString()).isEqualTo("accepted");
        assertThat(out(result).path("refs").asInt()).isEqualTo(2);
        assertThat(out(result).path("refsDropped").asInt()).isEqualTo(10);
        assertThat(sealed().refs()).extracting(Explanation.Citation::n).containsExactly(1, 12);
        assertThat(reasons(result))
                .anyMatch(r -> r.startsWith("ref [[2]] was dropped") && r.contains("a.Gone#x()"))
                .anyMatch(r -> r.startsWith("ref [[3]] was dropped") && r.contains("has 30 lines"))
                .anyMatch(r -> r.startsWith("ref [[4]] was dropped") && r.contains("is not a file"))
                .anyMatch(r -> r.startsWith("ref [[5]] was dropped") && r.contains("not a repository path"))
                .anyMatch(r -> r.startsWith("ref [[6]] was dropped") && r.contains("no call from"))
                .anyMatch(r -> r.startsWith("ref [[7]] was dropped") && r.contains("exactly one of"))
                .anyMatch(r -> r.startsWith("ref [[8]] was dropped") && r.contains("exactly one of"))
                .anyMatch(r -> r.startsWith("ref [[9]] was dropped") && r.contains("BASE commit"));
    }

    @Test
    void symbolsAndCallsAreDroppedWhenTheIndexIsNotReadyAndLinesStillChecked() {
        ArrayNode refs = mapper.createArrayNode();
        refs.addObject().put("symbol", SAVE);
        refs.addObject().put("path", SVC).put("start", 1).put("end", 2);
        ObjectNode args = edge(submission(refs), 0, SAVE, null);
        ExplainToolRegistry noIndex = ExplainTools.createRegistry(
                scope, sink, sources(new InMemoryCodeFacts()), mapper, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);

        ToolResult result = noIndex.call(scope, ExplainTools.SUBMIT, args);

        assertThat(out(result).path("refs").asInt()).isEqualTo(1);
        assertThat(out(result).path("refsDropped").asInt()).isEqualTo(2);
        assertThat(reasons(result)).anyMatch(r -> r.contains("has not been indexed"));
        assertThat(sealed().refs()).extracting(Explanation.Citation::n).containsExactly(2);
    }

    @Test
    void noRefOrEdgeCanNameACommitOrAPr() {
        for (String field : List.of("commit", "sha", "pr", "head")) {
            ArrayNode refs = mapper.createArrayNode();
            refs.addObject().put("symbol", SAVE).put(field, "ce96b7f03c29b216d773e6622df1b399e736d7c8");
            assertThat(submit(submission(refs)).error())
                    .as("refs[]." + field)
                    .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
            ObjectNode withEdge = edge(submission(null), 0, SAVE, null);
            ((ObjectNode) withEdge.path("stories")
                            .get(0)
                            .path("stageNotes")
                            .get(0)
                            .path("edge"))
                    .put(field, "ce96b7f03c29b216d773e6622df1b399e736d7c8");
            assertThat(submit(withEdge).error()).as("edge." + field).isPresent();
        }
        assertThat(sink.seal(scope.job())).isEmpty();
    }

    @Test
    void refsAreBoundedByTheContract() {
        ArrayNode many = mapper.createArrayNode();
        for (int i = 0; i < 51; i++) {
            many.addObject().put("symbol", SAVE);
        }
        assertThat(submit(submission(many)).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("validation_error"));
        ArrayNode badSide = mapper.createArrayNode();
        badSide.addObject().put("symbol", SAVE).put("side", "MAIN");
        assertThat(submit(submission(badSide)).error()).isPresent();
        ArrayNode zero = mapper.createArrayNode();
        zero.addObject().put("path", SVC).put("start", 0).put("end", 1);
        assertThat(submit(submission(zero)).error()).isPresent();
        ArrayNode fifty = mapper.createArrayNode();
        for (int i = 0; i < 50; i++) {
            fifty.addObject().put("path", SVC).put("start", i % 30 + 1).put("end", i % 30 + 1);
        }
        assertThat(out(submit(submission(fifty))).path("refs").asInt()).isEqualTo(50);
    }

    @Test
    void anExplanationWithGraphNotesServesTheToolAndStoresAsAnExplanation() {
        GraphNoteSink.InMemory notes = GraphNoteSink.inMemory();
        ExplainToolRegistry withNotes = ExplainTools.createRegistry(
                scope, sink, sources(facts), Optional.of(notes), mapper, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);

        assertThat(withNotes.listTools())
                .isEqualTo(ExplainTools.toolsWithGraphNotes())
                .contains(GraphNoteTools.TOOL);
        assertThat(registry().listTools()).isEqualTo(ExplainTools.tools()).doesNotContain(GraphNoteTools.TOOL);
        ObjectNode args = mapper.createObjectNode()
                .put("side", "HEAD")
                .put("note", "effect")
                .put("text", "saves");
        args.putObject("target").put("caller", RUN).put("callee", SAVE);

        ToolResult result = withNotes.call(scope, GraphNoteTools.TOOL, args);

        assertThat(out(result).path("status").asString()).isEqualTo("accepted");
        assertThat(notes.notes()).singleElement().satisfies(n -> {
            assertThat(n.run()).isEqualTo(GraphNoteSink.Run.EXPLAIN);
            assertThat(n.job()).isEqualTo(scope.job());
            assertThat(n.pr()).isEqualTo(scope.pr());
            assertThat(n.head()).isEqualTo(head);
        });
        // Another scope reaches no handler
        ExplainScope other = new ExplainScope(
                JobId.of("01JF5Q7A00000000000000J0B9"), PrNumber.of(7), base, head, Map.of("S1", Set.of(RUN)));
        assertThat(withNotes.call(other, GraphNoteTools.TOOL, args).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("forbidden"));
        assertThat(notes.notes()).hasSize(1);
    }
}
