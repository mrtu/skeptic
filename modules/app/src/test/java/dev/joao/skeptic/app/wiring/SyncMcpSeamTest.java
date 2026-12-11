package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.mcp.McpProtocol;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * X2: the seam between sync, git and the MCP read tools, crossed with nothing faked but GitHub. A SYNC enqueued over
 * HTTP fetches a fixture PR from a fixture origin over real git and records it with the app's recorders, and then
 * every read tool {@code tools/list} serves is called through {@code /mcp} with a job token for the synced head, its
 * answer checked against the tool's output schema in {@code contracts/mcp-tools.json}.
 *
 * <p>PR 104 has a file whose name holds a space, a failing CI check and a review thread without a path. PR 105 has a
 * file whose name holds a backslash, which git allows and {@code RepoPath} refuses (F1-1).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SyncMcpSeamTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final GitHubFixture GITHUB = GitHubFixture.create("skeptic-seam");
    private static final String SPACE_PATH = "docs/release notes.md";
    private static final String BACKSLASH_PATH = "scripts/win\\setup.txt";
    private static final String TEXT_UTILITIES = "src/main/java/io/example/helpers/TextUtilities.java";
    private static final String IS_BLANK = "io.example.helpers.TextUtilities#isBlank(java.lang.String)";

    /** The arguments each read tool is called with. A tool the server lists that is missing here fails the test. */
    private static final Map<String, ObjectNode> SPACE_ARGS = Map.ofEntries(
            Map.entry("github_pr", args()),
            Map.entry("github_threads", args()),
            Map.entry("github_checks", args()),
            Map.entry("ci_log", args().put("check", "build")),
            Map.entry("linear_issue", args().put("id", "ENG-42")),
            Map.entry("facts", args()),
            Map.entry("source", args().put("path", SPACE_PATH).put("side", "HEAD")),
            Map.entry("grep", args().put("pattern", "seam marker").put("side", "HEAD")),
            Map.entry("history", args().put("path", SPACE_PATH).put("side", "HEAD")),
            Map.entry("symbol", args().put("query", "TextUtilities")),
            // The isBlank(input) call in capitalize()
            Map.entry(
                    "definition",
                    args().put("path", TEXT_UTILITIES).put("line", 31).put("col", 13)),
            Map.entry("callers", args().put("symbol", IS_BLANK)),
            Map.entry("callees", args().put("symbol", IS_BLANK)),
            Map.entry("overrides", args().put("symbol", IS_BLANK)),
            Map.entry("paths_to_entry_points", args().put("symbol", IS_BLANK)),
            Map.entry("call_graph_diff", args()),
            Map.entry("compile_errors", args()),
            Map.entry("tests_for", args().put("path", SPACE_PATH)),
            // WF-5: the plan the analyse job stored once both sides were indexed, and its first unit
            Map.entry("plan", args()),
            Map.entry("unit", args().put("id", "U1")));

    /** Tools that are stubs by design (mcp README): they answer {@code not_available} and nothing else. */
    private static final Set<String> STUBS = Set.of("linear_issue");

    /**
     * MCP-3's navigation tools. A successful sync enqueues the index of its head and merge-base (WF-4), and the tools
     * are called once both are ready, so they answer from a real index.
     */
    private static final Set<String> NAVIGATION = Set.of(
            "symbol",
            "definition",
            "callers",
            "callees",
            "overrides",
            "paths_to_entry_points",
            "call_graph_diff",
            "compile_errors");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        CommitSha base = GITHUB.sha("pr101.head");
        GITHUB.pushPr(
                104,
                GITHUB.commit(
                        base,
                        Map.of(SPACE_PATH, "# Release notes\n\nseam marker one\nseam marker two\n"),
                        "Add release notes"));
        GITHUB.pushPr(
                105, GITHUB.commit(base, Map.of(BACKSLASH_PATH, "seam marker on windows\n"), "Add a Windows script"));
        GITHUB.prContext();
        String ci =
                "[{\"name\": \"build\", \"conclusion\": \"FAILURE\"}, {\"name\": \"lint\", \"conclusion\": \"SUCCESS\"}]";
        String threads = """
                [{"resolved": false, "author": "reviewer", "path": "%s", "line": 3, "snippet": "Typo here"},
                 {"resolved": false, "author": "reviewer", "snippet": "A comment on the whole PR"}]""".formatted(SPACE_PATH);
        GITHUB.snapshot(104, ci, threads);
        GITHUB.snapshot(105, ci, "[]");

        registry.add("skeptic.git.main-clone", GITHUB.main::toString);
        registry.add("skeptic.sync.gh-path", GITHUB.gh::toString);
        registry.add(
                "skeptic.sync.linear-path",
                () -> GITHUB.root.resolve("no-linear").toString());
        registry.add("skeptic.skill-dir", GITHUB.skillDir::toString);
        registry.add("skeptic.run-root", () -> GITHUB.root.resolve("runs").toString());
        registry.add(
                "skeptic.review.reviews-dir",
                () -> GITHUB.root.resolve("pr-analysis").toString());
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    TokenIssuer tokens;

    @Autowired
    CodeFacts code;

    @Test
    void everyReadToolAnswersWithinItsSchemaForAPathWithASpaceAFailingCheckAndAThreadWithoutAPath() {
        Map<String, JsonNode> outputs = callEveryReadTool(104, SPACE_ARGS);

        assertThat(outputs.get("github_pr").get("ci").get("failing").asInt()).isEqualTo(1);
        JsonNode threads = outputs.get("github_threads").get("threads");
        assertThat(threads).hasSize(2);
        assertThat(threads.get(0).get("path").asString()).isEqualTo(SPACE_PATH);
        assertThat(threads.get(1).has("path")).as("a thread on the whole PR").isFalse();
        assertThat(outputs.get("source").toString()).contains("seam marker two");
        assertThat(outputs.get("grep").toString()).contains(SPACE_PATH.replace("\\", "\\\\"));
        assertThat(outputs.get("history").toString()).contains("Add release notes");
        assertThat(outputs.get("tests_for").get("byName").asBoolean())
                .as("head is indexed, so tests are found through the index")
                .isFalse();
        assertThat(outputs.get("definition").toString()).contains(IS_BLANK);
        assertThat(outputs.get("callers").toString()).contains("TextUtilities#capitalize(java.lang.String)");
        assertThat(outputs.get("symbol").toString()).contains("io.example.helpers.TextUtilities");
        assertThat(outputs.get("plan").get("units")).isNotEmpty();
        assertThat(outputs.get("plan").at("/units/0/id").asString()).isEqualTo("U1");
        assertThat(outputs.get("plan").at("/index/available").asBoolean()).isTrue();
        assertThat(outputs.get("plan").toString()).contains(SPACE_PATH);
        assertThat(outputs.get("unit").get("id").asString()).isEqualTo("U1");
    }

    /** Before FIX-7 the sync failed with "backslash in path: scripts/win\setup.txt", the scenario of F1-1. */
    @Test
    void aPathWithABackslashNeitherFailsTheSyncNorAnyReadTool() {
        Map<String, ObjectNode> backslash = new LinkedHashMap<>(SPACE_ARGS);
        backslash.put("source", args().put("path", BACKSLASH_PATH).put("side", "HEAD"));
        backslash.put("history", args().put("path", BACKSLASH_PATH).put("side", "HEAD"));

        Map<String, JsonNode> outputs = callEveryReadTool(105, backslash);

        assertThat(outputs.get("source").toString()).contains("seam marker on windows");
    }

    /**
     * The tool errors git's answers turn into on this seam: a missing file whose name holds a space is
     * {@code not_found} (F1-2), and a pattern git grep refuses is {@code invalid_pattern} (F3-1), never an internal
     * error.
     */
    @Test
    void gitsRefusalsBecomeTheContractsToolErrors() {
        JobId sync = sync(104);
        PrSnapshot snapshot = snapshots.latest(PrNumber.of(104)).orElseThrow();
        BearerToken token = tokens.issue(
                new ReviewScope(sync, PrNumber.of(104), snapshot.mergeBase(), snapshot.head(), Set.of()),
                Duration.ofHours(1));

        assertThat(errorCode(
                        token,
                        "source",
                        args().put("path", "docs/no such notes.md").put("side", "HEAD")))
                .isEqualTo("not_found");
        assertThat(errorCode(
                        token, "grep", args().put("pattern", "seam (marker").put("side", "HEAD")))
                .isEqualTo("invalid_pattern");
    }

    private String errorCode(BearerToken token, String tool, ObjectNode arguments) {
        ObjectNode params = JSON.createObjectNode();
        params.put("name", tool);
        params.set("arguments", arguments);
        JsonNode result = rpc(token, request("tools/call", params));
        assertThat(result.path("isError").asBoolean(false))
                .as("%s answered %s", tool, result)
                .isTrue();
        String text = result.get("content").get(0).get("text").asString();
        return JSON.readTree(text).path("error").path("code").asString(text);
    }

    /** Syncs the PR, then calls every read tool the server lists, each answer checked against its output schema. */
    private Map<String, JsonNode> callEveryReadTool(int pr, Map<String, ObjectNode> arguments) {
        JobId sync = sync(pr);
        PrSnapshot snapshot = snapshots.latest(PrNumber.of(pr)).orElseThrow();
        BearerToken token = tokens.issue(
                new ReviewScope(sync, PrNumber.of(pr), snapshot.mergeBase(), snapshot.head(), Set.of()),
                Duration.ofHours(1));
        Map<String, JsonNode> contract = readToolContracts();
        for (CommitSha commit : List.of(snapshot.head(), snapshot.mergeBase())) {
            GitHubFixture.await(
                    "the index of " + commit.shortHex() + " after the sync",
                    () -> code.status(commit)
                            .filter(s -> s.state() != IndexStatus.State.INDEXING)
                            .isPresent());
            assertThat(code.status(commit).orElseThrow().state())
                    .as("index of %s", commit.shortHex())
                    .isEqualTo(IndexStatus.State.READY);
        }
        // The last index to land enqueues the analyse of the head (WF-5): plan and unit are called once it succeeded,
        // so they answer the stored plan, never "not analysed" by timing
        GitHubFixture.await(
                "the analyse of " + snapshot.head().shortHex(),
                () -> analyses(pr, snapshot.head()).stream()
                        .anyMatch(j -> j.status().isTerminal()));
        assertThat(analyses(pr, snapshot.head()))
                .as("the analyse of PR %d", pr)
                .anySatisfy(j -> assertThat(j.status()).as("%s", j.error()).isEqualTo(JobStatus.SUCCEEDED));

        JsonNode listed = rpc(token, request("tools/list", JSON.createObjectNode()));
        List<String> readTools = new ArrayList<>();
        listed.get("tools").forEach(tool -> {
            if (contract.containsKey(tool.get("name").asString())) {
                readTools.add(tool.get("name").asString());
            }
        });
        assertThat(readTools).as("read tools served").containsAll(NAVIGATION).contains("tests_for");
        assertThat(arguments.keySet())
                .as("arguments for every read tool served")
                .containsAll(readTools);

        Map<String, JsonNode> outputs = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (String tool : readTools) {
            ObjectNode params = JSON.createObjectNode();
            params.put("name", tool);
            params.set("arguments", arguments.get(tool).deepCopy());
            JsonNode result = rpc(token, request("tools/call", params));
            JsonNode data = result.get("structuredContent");
            boolean error = result.path("isError").asBoolean(false);
            if (STUBS.contains(tool)) {
                if (!error || !result.toString().contains("not_available")) {
                    problems.add(tool + " is a stub and must answer not_available: " + result);
                }
                continue;
            }
            if (error || data == null) {
                problems.add(tool + " failed: " + result);
                continue;
            }
            Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(contract.get(tool).get("outputSchema"));
            List<Error> errors = schema.validate(data);
            if (!errors.isEmpty()) {
                problems.add(tool + " breaks its output schema: " + errors + " in " + data);
            }
            outputs.put(tool, data);
        }
        assertThat(problems).isEmpty();
        return outputs;
    }

    private List<Job> analyses(int pr, CommitSha head) {
        return queue.list(dev.joao.skeptic.jobs.JobFilter.forPr(pr)).stream()
                .filter(j -> j.type() == dev.joao.skeptic.core.job.JobType.ANALYSE)
                .filter(j -> j.headSha().filter(head.hex()::equals).isPresent())
                .toList();
    }

    private JobId sync(int pr) {
        Api.Response created = new Api(mvc).post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":" + pr + "}");
        assertThat(created.status()).as(created.json().toString()).isIn(200, 202);
        JobId id = JobId.of(created.json().get("id").asString());
        GitHubFixture.await(
                "the sync of PR " + pr + " to finish",
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        Job job = queue.findById(id).orElseThrow();
        assertThat(job.status()).as("the sync of PR %d: %s", pr, job.error()).isEqualTo(JobStatus.SUCCEEDED);
        return id;
    }

    private JsonNode rpc(BearerToken token, String body) {
        MvcTestResult result = mvc.post()
                .uri("/mcp")
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
                .content(body)
                .exchange();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode response =
                JSON.readTree(new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8));
        if (!response.has("result")) {
            throw new AssertionError("not a result: " + response);
        }
        return response.get("result");
    }

    private static String request(String method, ObjectNode params) {
        ObjectNode meta = params.putObject("_meta");
        meta.put("io.modelcontextprotocol/protocolVersion", McpProtocol.PROTOCOL_VERSION);
        ObjectNode request = JSON.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", 1);
        request.put("method", method);
        request.set("params", params);
        return JSON.writeValueAsString(request);
    }

    /** The read tools of {@code contracts/mcp-tools.json}, by name. */
    private static Map<String, JsonNode> readToolContracts() {
        try (InputStream in = SyncMcpSeamTest.class.getResourceAsStream("/mcp/mcp-tools.json")) {
            if (in == null) {
                throw new AssertionError("mcp/mcp-tools.json is not on the classpath");
            }
            Map<String, JsonNode> tools = new LinkedHashMap<>();
            JSON.readTree(in).get("tools").forEach(tool -> {
                if (tool.get("kind").asString().equals("read")) {
                    tools.put(tool.get("name").asString(), tool);
                }
            });
            return tools;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static ObjectNode args() {
        return JSON.createObjectNode();
    }
}
