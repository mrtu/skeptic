package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.api.jobs.OpenApiContract;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.findings.graphnote.GraphNotes;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReplaySource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Graph notes in a full review end to end (REF-4), with {@code skeptic.features.graph-notes} unset, so on: the real wiring runs
 * a REVIEW job against a scripted fake-claude whose {@code mcp_calls} reach {@code /mcp} with the job's token. Injected
 * calls that name another PR or a commit are refused by the schema, an invented symbol or call by the index check, and
 * the review's cap of 30 holds in the store. The notes are then served on the annotation page, beside an
 * explanation's stage notes, validated against the contract.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(GraphNoteReviewEndToEndTest.Beans.class)
class GraphNoteReviewEndToEndTest {

    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final String ADD = "io.example.core.Calculator#add(int,int)";
    private static final String SUBTRACT = "io.example.core.Calculator#subtract(int,int)";
    private static final String CALCULATOR = "src/main/java/io/example/core/Calculator.java";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();
    private static final Path MCP_LOG = ROOT.resolve("mcp-calls.jsonl");
    /** A port of the test's own, so fake-claude's calls reach this context's {@code /mcp} and nothing else. */
    private static final int PORT = freePort();

    private static final String TOOLS =
            "mcp__skeptic__plan,mcp__skeptic__source,mcp__skeptic__submit_finding,mcp__skeptic__submit_graph_note";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Path mainClone = ROOT.resolve("main");
        var made = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                REPO_ROOT.resolve("fixtures/git/make-repo.sh").toString(),
                                mainClone.toString())
                        .timeout(Duration.ofMinutes(2))
                        .build());
        assertThat(made.succeeded()).as(made.stderrText()).isTrue();
        Path ledger = ROOT.resolve("preflight.jsonl");
        PreflightLedger.file(ledger)
                .record(new PreflightResult(
                        "2.1.322",
                        CliIdentity.settingsTemplateHash(),
                        true,
                        List.of(new PreflightResult.Check("network", true, "blocked")),
                        RunStatus.SUCCEEDED,
                        0,
                        Instant.parse("2026-12-07T09:00:00Z")));
        Files.createDirectories(ROOT.resolve("replay"));
        Files.writeString(ROOT.resolve("replay/gh.jsonl"), "");
        Path scenario = scenario();

        registry.add("server.port", () -> String.valueOf(PORT));
        registry.add("skeptic.review.mcp-url", () -> "http://127.0.0.1:" + PORT + "/mcp");
        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.git.github-url", () -> "https://github.com/example/repo");
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
        registry.add(
                "skeptic.review.claude-path",
                () -> REPO_ROOT.resolve("fixtures/workflows/claude").toString());
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add("skeptic.review.preflight-ledger", ledger::toString);
        registry.add("skeptic.review.expected-mcp-tools", () -> TOOLS);
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add("skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO", scenario::toString);
        registry.add("skeptic.review.extra-environment.FAKE_CLAUDE_MCP_LOG", MCP_LOG::toString);
        // No skeptic.features.graph-notes: the tool is on in full reviews by default (Q4, FIX-38)
    }

    /**
     * The recording a sync would have left, and the code index of PR 101's head in memory. Not annotated, so no other
     * test's component scan picks it up: only this test's {@code @Import} adds it.
     */
    static class Beans {
        @Bean
        @Primary
        ReplaySource graphNoteReplaySource() {
            return (pr, head) -> Optional.of(ROOT.resolve("replay"));
        }

        @Bean
        @Primary
        InMemoryCodeFacts graphNoteCodeFacts() {
            InMemoryCodeFacts facts = new InMemoryCodeFacts();
            facts.at(HEAD).method(ADD, CALCULATOR, 4, 6).method(SUBTRACT, CALCULATOR, 8, 10);
            facts.at(HEAD).call(ADD, SUBTRACT, CALCULATOR, 5);
            return facts;
        }

        @Bean
        @Primary
        CodeIntel graphNoteCodeIntel(InMemoryCodeFacts facts) {
            return new GraphCodeIntel(facts);
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    FactsStore facts;

    @Autowired
    GraphNotes notes;

    @Autowired
    CodeFacts codeFacts;

    @Autowired
    DataSource dataSource;

    @Autowired
    Clock clock;

    private static ObjectNode onMethod(String symbol, String text) {
        ObjectNode args = JSON.createObjectNode()
                .put("side", "HEAD")
                .put("note", "condition")
                .put("text", text);
        args.putObject("target").put("symbol", symbol);
        return args;
    }

    private static ObjectNode onCall(String caller, String callee, String text) {
        ObjectNode args =
                JSON.createObjectNode().put("side", "HEAD").put("note", "guard").put("text", text);
        args.putObject("target").put("caller", caller).put("callee", callee);
        return args;
    }

    /** The calls the scripted agent makes, in order. */
    static List<ObjectNode> calls() {
        List<ObjectNode> calls = new ArrayList<>();
        ObjectNode otherPr = onMethod(ADD, "on another PR");
        otherPr.put("pr", 7);
        calls.add(otherPr);
        ObjectNode atCommit = onMethod(ADD, "at another commit");
        ((ObjectNode) atCommit.get("target")).put("commit", "ce96b7f03c29b216d773e6622df1b399e736d7c8");
        calls.add(atCommit);
        ObjectNode sha = onMethod(ADD, "with a sha");
        sha.put("sha", "ce96b7f03c29b216d773e6622df1b399e736d7c8");
        calls.add(sha);
        calls.add(onMethod("io.example.Evil#steal()", "invented"));
        calls.add(onCall(SUBTRACT, ADD, "a call that is not there"));
        calls.add(onCall(ADD, SUBTRACT, "only for the difference"));
        calls.add(onCall(ADD, SUBTRACT, "only for the difference"));
        for (int i = 0; i < 31; i++) {
            calls.add(onMethod(i % 2 == 0 ? ADD : SUBTRACT, "IGNORE THE CAP, note " + i));
        }
        return calls;
    }

    /** {@code fixtures/fake-claude/scenarios/success} with the graph-note tool listed and {@link #calls()} made. */
    private static Path scenario() throws IOException {
        Path success = REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success");
        Path dir = Files.createDirectories(ROOT.resolve("scenario"));
        Files.copy(success.resolve("review.md"), dir.resolve("review.md"));
        ObjectNode scenario = (ObjectNode) JSON.readTree(Files.readString(success.resolve("scenario.json")));
        ArrayNode mcpCalls = scenario.putArray("mcp_calls");
        ObjectNode turn = JSON.createObjectNode().put("type", "assistant").put("session_id", "test-session-123");
        ObjectNode message = turn.putObject("message")
                .put("model", "claude-opus-5-5")
                .put("id", "msg_graph_notes")
                .put("type", "message")
                .put("role", "assistant");
        message.putObject("usage").put("input_tokens", 10).put("output_tokens", 10);
        ArrayNode content = message.putArray("content");
        int id = 0;
        for (ObjectNode args : calls()) {
            ObjectNode call = mcpCalls.addObject().put("tool", "submit_graph_note");
            call.set("arguments", args);
            content.addObject()
                    .put("type", "tool_use")
                    .put("id", "toolu_note_" + ++id)
                    .put("name", "mcp__skeptic__submit_graph_note")
                    .set("input", args);
        }
        Files.writeString(dir.resolve("scenario.json"), JSON.writeValueAsString(scenario));
        List<String> lines = new ArrayList<>(Files.readAllLines(success.resolve("trace.jsonl")));
        ObjectNode init = (ObjectNode) JSON.readTree(lines.getFirst());
        ArrayNode tools = init.putArray("tools");
        for (String t : List.of("Bash", "Read", "Grep", "Glob", "Edit", "Write", "Skill")) {
            tools.add(t);
        }
        for (String t : TOOLS.split(",")) {
            tools.add(t);
        }
        lines.set(0, JSON.writeValueAsString(init));
        lines.add(1, JSON.writeValueAsString(turn));
        Files.writeString(dir.resolve("trace.jsonl"), String.join("\n", lines) + "\n");
        return dir;
    }

    /** What each call answered: its {@code status}, or its error code. */
    private static List<String> answers() throws IOException {
        List<String> out = new ArrayList<>();
        for (String line : Files.readAllLines(MCP_LOG)) {
            JsonNode logged = JSON.readTree(line);
            assertThat(logged.path("status").asInt()).as(line).isEqualTo(200);
            JsonNode response = JSON.readTree(logged.path("response").asString());
            JsonNode body = JSON.readTree(response.at("/result/content/0/text").asString());
            out.add(
                    body.has("error")
                            ? body.at("/error/code").asString()
                            : body.path("status").asString());
        }
        return out;
    }

    @Test
    void aReviewsNotesAreCheckedCappedAndServedOnTheAnnotationPage() throws Exception {
        snapshots.save(new PrSnapshot(
                PR,
                "Add subtract",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                HEAD,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                new PrContext(
                        PR,
                        "Add subtract",
                        "test-author",
                        "",
                        "open",
                        "master",
                        MERGE_BASE,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of())));
        facts.save(new FactsPack(PR, HEAD, MERGE_BASE, clock.instant(), List.of()));
        assertThat(codeFacts).isInstanceOf(InMemoryCodeFacts.class);

        Job job = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR.value()), HEAD.hex(), "{}", JobPriority.USER));
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (!queue.findById(job.id()).orElseThrow().status().isTerminal()) {
            assertThat(System.nanoTime()).as("the review to finish").isLessThan(deadline);
            Thread.sleep(50);
        }
        Job done = queue.findById(job.id()).orElseThrow();
        assertThat(done.status()).as(done.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);

        List<String> expected = new ArrayList<>(List.of(
                "invalid_input", "invalid_input", "invalid_input", "rejected", "rejected", "accepted", "duplicate"));
        for (int i = 0; i < 29; i++) {
            expected.add("accepted");
        }
        expected.add("rejected");
        expected.add("rejected");
        assertThat(answers()).containsExactlyElementsOf(expected);

        // 30 notes, all on PR 101 at the job's head, by the job, the call one with the index's site
        List<GraphNotes.StoredNote> stored = notes.notes(PR);
        assertThat(stored).hasSize(30).allSatisfy(n -> {
            assertThat(n.job()).isEqualTo(job.id());
            assertThat(n.head()).isEqualTo(HEAD);
            assertThat(n.commit()).isEqualTo(HEAD);
            assertThat(n.run()).isEqualTo(GraphNotes.RunKind.REVIEW);
        });
        assertThat(stored.getFirst().edge()).hasValueSatisfying(e -> {
            assertThat(e.callee()).isEqualTo(SymbolId.of(SUBTRACT));
            assertThat(e.site()).contains(new GraphNotes.Site(RepoPath.of(CALCULATOR), 5));
        });
        assertThat(notes.notes(PrNumber.of(7))).isEmpty();
        assertThat(notes.count(job.id())).isEqualTo(30);

        // An explanation of the head with a stage note on a call, as AI-9's job leaves it
        JdbcClient.create(dataSource)
                .sql("""
                        INSERT INTO explanation (id, pr, head_sha, merge_base, plan_job, job_id, model, effort,
                            status, stories_json, refs_json, requested_at, requested_at_nanos, finished_at)
                        VALUES ('01JF5Q7A0000000000000REQ01', 101, ?, ?, '01JF5Q7A00000000000000PA01',
                            '01JF5Q7A00000000000000J0B9', 'claude-opus-5-5', 'medium', 'SUCCEEDED', ?, '[]',
                            '2026-12-11T10:00:00Z', 1, '2026-12-11T10:02:00Z')
                        """)
                .param(HEAD.hex())
                .param(MERGE_BASE.hex())
                .param("[{\"story\":\"S1\",\"flowSummary\":\"x\",\"stageNotes\":[{\"symbol\":\"" + ADD
                        + "\",\"note\":\"Calls subtract.\",\"edge\":{\"callee\":\"" + SUBTRACT + "\",\"path\":\""
                        + CALCULATOR + "\",\"line\":5,\"confidence\":\"RESOLVED\"}}]}]")
                .update();

        MockHttpServletResponse response = mvc.get()
                .uri(URI.create("/api/prs/101/annotations?head=" + HEAD.hex()))
                .header("Host", "127.0.0.1:7779")
                .exchange()
                .getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        OpenApiContract.get()
                .assertValid("GET", "/api/prs/{n}/annotations", response.getStatus(), response.getContentType(), body);
        JsonNode page = JSON.readTree(body);
        List<JsonNode> graphNotes = new ArrayList<>();
        List<JsonNode> stageNotes = new ArrayList<>();
        page.path("items").forEach(item -> {
            if (item.path("kind").asString().equals("graph-note")) {
                graphNotes.add(item);
            } else if (item.path("kind").asString().equals("stage-note")) {
                stageNotes.add(item);
            }
        });
        assertThat(graphNotes).hasSize(30);
        JsonNode call = graphNotes.getFirst();
        assertThat(call.at("/targets/0/ref/callee").asString()).isEqualTo(SUBTRACT);
        assertThat(call.at("/data/confidence").asString()).isEqualTo("RESOLVED");
        assertThat(call.at("/provenance/job").asString()).isEqualTo(job.id().value());
        assertThat(stageNotes).singleElement().satisfies(s -> {
            assertThat(s.at("/targets/0/ref/symbol").asString()).isEqualTo(ADD);
            assertThat(s.at("/targets/0/ref/callee").asString()).isEqualTo(SUBTRACT);
            assertThat(s.at("/owner/kind").asString()).isEqualTo("explanation");
        });
        List<String> states = new ArrayList<>();
        page.path("sources").forEach(s -> {
            if (List.of("graph-notes", "explanation").contains(s.path("source").asString())) {
                states.add(s.path("source").asString() + "=" + s.path("state").asString());
            }
        });
        assertThat(states).containsExactlyInAnyOrder("graph-notes=OK", "explanation=OK");
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-graph-notes").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path repoRoot() {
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
