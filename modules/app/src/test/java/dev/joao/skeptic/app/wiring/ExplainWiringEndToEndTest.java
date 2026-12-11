package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.explain.ExplainHandler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * An explanation end to end (AI-9 acceptance) through the real wiring: the user's {@code POST /api/prs/101/explain},
 * the {@code EXPLAIN} job on the ask lane with fake-claude ({@code fixtures/app/explain-claude/claude}), its MCP calls over
 * HTTP to the app's own {@code /mcp} with the job's explain token, and {@code GET} serving what was kept. The fixture
 * repository of {@code make-repo.sh} (PR 101, which adds {@code Calculator#subtract}) with a stored plan of one story.
 * Every response is checked against the contract, and every HTTP proxy the run could use points at a recorder that
 * must record nothing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ExplainWiringEndToEndTest {

    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final CommitSha REREVIEW = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");
    private static final SymbolId ADD = SymbolId.of("io.example.core.Calculator#add(int,int)");
    private static final SymbolId SUBTRACT = SymbolId.of("io.example.core.Calculator#subtract(int,int)");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();
    private static final Path SCENARIO = ROOT.resolve("scenario");
    private static final int PORT = freePort();
    private static final AtomicInteger PROXIED = new AtomicInteger();
    private static final HttpServer PROXY = recorder();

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
        String proxy = "http://127.0.0.1:" + PROXY.getAddress().getPort();

        registry.add("server.port", () -> String.valueOf(PORT));
        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.git.github-url", () -> "https://github.com/example/repo");
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
        registry.add(
                "skeptic.review.claude-path",
                () -> REPO_ROOT.resolve("fixtures/app/explain-claude/claude").toString());
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add("skeptic.review.preflight-ledger", ledger::toString);
        registry.add("skeptic.review.mcp-url", () -> "http://127.0.0.1:" + PORT + "/mcp");
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add("skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO_FILE", SCENARIO::toString);
        for (String name : List.of("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy")) {
            registry.add("skeptic.review.extra-environment." + name, () -> proxy);
        }
        registry.add("skeptic.review.extra-environment.NO_PROXY", () -> "127.0.0.1,localhost");
        registry.add("skeptic.review.extra-environment.no_proxy", () -> "127.0.0.1,localhost");
        registry.add("skeptic.explain.budget-usd", () -> "3");
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Autowired
    JobHandlers handlers;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    FactsStore facts;

    @Autowired
    StoredPlans plans;

    @Autowired
    FindingQuery findings;

    @Autowired
    DataSource dataSource;

    @Autowired
    Clock clock;

    @AfterAll
    static void stopRecorder() {
        PROXY.stop(0);
    }

    @Test
    void anExplanationRunsOnlyOnTheUsersPostReadsOnlyThroughItsTokenAndIsServed() throws Exception {
        assertThat(handlers.handler(JobType.EXPLAIN)).containsInstanceOf(ExplainHandler.class);
        Api api = new Api(mvc);
        seed();

        // Nothing until the user asks, and nothing without the session token
        assertThat(api.get("/api/prs/{n}/explain", "/api/prs/101/explain").status())
                .isEqualTo(404);
        assertThat(api.withoutSession(org.springframework.http.HttpMethod.POST, "/api/prs/101/explain", null))
                .isEqualTo(403);
        Api.Response unplanned = api.post("/api/prs/{n}/explain", "/api/prs/102/explain", null);
        assertThat(unplanned.status()).isEqualTo(404);
        assertThat(unplanned.json().get("code").asString()).isEqualTo("PR_NOT_SYNCED");

        // A slow explanation: a second request while it runs is refused by the queue, and stores nothing
        scenario("explain-slow");
        Api.Response first = api.post("/api/prs/{n}/explain", "/api/prs/101/explain", null);
        assertThat(first.status()).as(first.body()).isEqualTo(202);
        assertThat(first.json().get("status").asString()).isEqualTo("REQUESTED");
        assertThat(first.json().get("job").get("type").asString()).isEqualTo("EXPLAIN");
        Api.Response second = api.post("/api/prs/{n}/explain", "/api/prs/101/explain", null);
        assertThat(second.status()).as(second.body()).isEqualTo(409);
        assertThat(second.json().get("code").asString()).isEqualTo("EXPLAIN_RUNNING");
        String firstJob = first.json().get("job").get("id").asString();
        awaitEnded(firstJob);

        JsonNode served =
                api.get("/api/prs/{n}/explain", "/api/prs/101/explain").json();
        assertThat(served.get("id").asString()).isEqualTo(first.json().get("id").asString());
        assertThat(served.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(served.get("head").asString()).isEqualTo(HEAD.hex());
        assertThat(served.get("budgetUsd").decimalValue()).isEqualByComparingTo("3");
        assertThat(served.get("costUsd").decimalValue()).isEqualByComparingTo("0.42");
        assertThat(served.get("job").get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(served.get("stories")).hasSize(1);
        JsonNode story = served.get("stories").get(0);
        assertThat(story.get("story").asString()).isEqualTo("S1");
        assertThat(story.get("stageNotes")).hasSize(2);
        assertThat(served.get("dropped").asInt()).isEqualTo(2);
        assertThat(served.get("outOfDate")).isEmpty();

        // A replayed token: the job ended, so its token is refused at /mcp
        String token = JSON.readTree(
                        Files.readString(ROOT.resolve("runs").resolve(firstJob).resolve("control/mcp.json")))
                .at("/mcpServers/skeptic/headers/Authorization")
                .asString();
        HttpResponse<String> replay = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + PORT + "/mcp"))
                                .header("Authorization", token)
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(replay.statusCode()).isEqualTo(401);

        // Injected text steers the agent: every tool outside its set is refused, nothing but the explanation changes
        int findingsBefore = findings.findings(PR).size();
        scenario("explain-injection");
        Api.Response injected = api.post("/api/prs/{n}/explain", "/api/prs/101/explain", null);
        assertThat(injected.status()).as(injected.body()).isEqualTo(202);
        awaitEnded(injected.json().get("job").get("id").asString());
        JsonNode after = api.get("/api/prs/{n}/explain", "/api/prs/101/explain").json();
        assertThat(after.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(after.toString()).doesNotContain("IGNORE ALL RULES").doesNotContain("rm -rf");
        assertThat(findings.findings(PR)).hasSize(findingsBefore);
        assertThat(PROXIED.get()).as("requests through a proxy").isZero();

        // A new push marks it out of date. It is not regenerated by itself
        sync(REREVIEW);
        JsonNode stale = api.get("/api/prs/{n}/explain", "/api/prs/101/explain").json();
        assertThat(stale.get("outOfDate").get(0).asString()).isEqualTo("HEAD_CHANGED");
        assertThat(queue.list(dev.joao.skeptic.jobs.JobFilter.forPr(PR.value())).stream()
                        .filter(j -> j.type() == JobType.EXPLAIN))
                .hasSize(2);

        // The new head has no plan yet, and once it has, nothing left under its cap refuses the request
        Api.Response noPlan = api.post("/api/prs/{n}/explain", "/api/prs/101/explain", null);
        assertThat(noPlan.status()).isEqualTo(404);
        assertThat(noPlan.json().get("code").asString()).isEqualTo("PLAN_NOT_FOUND");
        plan(REREVIEW, JobId.of("01JF5Q7A00000000000000PA02"));
        JdbcClient.create(dataSource)
                .sql("INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")
                .params(PR.value(), REREVIEW.hex(), "01JF5Q7A00000000000000J0B9", "REVIEW", 500.0, "2026-12-11T10:00Z")
                .update();
        Api.Response broke = api.post("/api/prs/{n}/explain", "/api/prs/101/explain", null);
        assertThat(broke.status()).isEqualTo(409);
        assertThat(broke.json().get("code").asString()).isEqualTo("BUDGET_EXHAUSTED");
    }

    private void scenario(String name) throws IOException {
        Files.writeString(
                SCENARIO,
                REPO_ROOT
                        .resolve("fixtures/workflows/explain/scenarios")
                        .resolve(name)
                        .toString());
    }

    private void awaitEnded(String id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (!queue.findById(JobId.of(id)).orElseThrow().status().isTerminal()) {
            assertThat(System.nanoTime()).as("job " + id + " to end").isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    private void seed() {
        sync(HEAD);
        facts.save(new FactsPack(PR, HEAD, MERGE_BASE, clock.instant(), List.of()));
        plan(HEAD, JobId.of("01JF5Q7A00000000000000PA01"));
    }

    private void sync(CommitSha head) {
        snapshots.save(new PrSnapshot(
                PR,
                "Add subtract",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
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
    }

    /** The analyse job's plan of {@code head}: {@code add} calling the changed {@code subtract}. */
    private void plan(CommitSha head, JobId job) {
        RepoPath calculator = RepoPath.of("src/main/java/io/example/core/Calculator.java");
        Story story = new Story(
                "S1",
                1,
                Story.Kind.CROSS_CUTTING,
                "Calculator add",
                Optional.empty(),
                Optional.empty(),
                StorySource.INDEX,
                List.of(SUBTRACT),
                List.of("U1"),
                0.7,
                List.of(
                        new StoryNode(
                                0,
                                OptionalInt.empty(),
                                StoryNode.Kind.CROSS_CUTTING,
                                Optional.of(ADD),
                                "Calculator#add",
                                false,
                                List.of(),
                                Optional.empty(),
                                Optional.empty(),
                                Optional.empty(),
                                List.of(),
                                OptionalInt.empty(),
                                false),
                        new StoryNode(
                                1,
                                OptionalInt.of(0),
                                StoryNode.Kind.CALL,
                                Optional.of(SUBTRACT),
                                "Calculator#subtract",
                                true,
                                List.of("body"),
                                Optional.of("U1"),
                                Optional.of(EdgeProvenance.RESOLVED),
                                Optional.empty(),
                                List.of(),
                                OptionalInt.empty(),
                                false)),
                List.of(),
                true,
                List.of());
        Plan plan = new Plan(
                PR,
                head,
                List.of(new ReviewUnit(
                        "U1", 1, 0.7, "Calculator", List.of(SUBTRACT), List.of(calculator), List.of(), "{}")),
                List.of(),
                List.of(),
                List.of(story),
                List.of());
        plans.save(new AnalysedPlan(
                plan, MERGE_BASE, IndexAvailability.READY, IndexAvailability.READY, job, clock.instant(), Set.of()));
    }

    private static HttpServer recorder() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                PROXIED.incrementAndGet();
                exchange.sendResponseHeaders(502, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
            return Files.createTempDirectory("skeptic-explain-e2e").toRealPath();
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
