package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.api.findings.AskRequests;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.workflows.ask.AskHandler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * An agent's reply end to end (THR-5 acceptance) through the real wiring: the user's Send on the API, the {@code ASK}
 * job on its lane with fake-claude ({@code fixtures/app/ask-claude}), its MCP calls over HTTP to the app's own {@code
 * /mcp} with the job's ask token, the thread, accepting the proposal and the export writing it as a {@code human pass}.
 * The fixture repository of {@code make-repo.sh} (PR 101), the review file of fake-claude's {@code success} merged as a
 * review would. Every HTTP proxy the run could use points at a recorder that must record nothing.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(AskEndToEndTest.Beans.class)
class AskEndToEndTest {

    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final String REVIEW = "NO-ISSUE_pr_101_review.md";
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
                () -> REPO_ROOT.resolve("fixtures/app/ask-claude").toString());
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
    }

    /** The stub linter takes a human pass: no need to wait for the probe. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Beans {
        @Bean
        @Primary
        LinterProbe acceptingLinterProbe() {
            return LinterProbe.accepting();
        }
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
    DataSource dataSource;

    @Autowired
    UlidGenerator ids;

    @Autowired
    GitObjects git;

    @Autowired
    DiffSource diffs;

    @Autowired
    LineMapper lines;

    @Autowired
    Clock clock;

    @Autowired
    AskRequests askRequests;

    @AfterAll
    static void stopRecorder() {
        PROXY.stop(0);
    }

    @Test
    void aReplyProposesTheUserAcceptsAndTheExportWritesIt() throws Exception {
        assertThat(handlers.handler(JobType.ASK)).containsInstanceOf(AskHandler.class);
        Api api = new Api(mvc);
        Path file = seed();
        String key = findingKey(api);

        // Send: the message, and the reply enqueued with it
        scenario("fixtures/workflows/scenarios/ask-propose-101");
        Api.Response sent = api.post(
                "/api/findings/{key}/thread/messages",
                "/api/findings/" + key + "/thread/messages",
                "{\"text\":\"Is the org really unchecked?\",\"ask\":true}");
        assertThat(sent.status()).as(sent.body()).isEqualTo(202);
        String question = sent.json().get("message").get("id").asString();
        awaitEnded(sent.json().get("job").get("id").asString());

        JsonNode thread = api.get("/api/findings/{key}/thread", "/api/findings/" + key + "/thread")
                .json();
        assertThat(thread.get("messages")).hasSize(2);
        JsonNode reply = thread.get("messages").get(1);
        assertThat(reply.get("author").asString()).isEqualTo("AGENT");
        assertThat(reply.get("replyTo").asString()).isEqualTo(question);
        assertThat(reply.get("text").asString()).isEqualTo(mcpArgument("ask-propose-101", "thread_reply", "/text"));
        assertThat(reply.get("costUsd").decimalValue()).isPositive();
        assertThat(thread.get("proposals")).hasSize(2);
        assertThat(reply.get("proposals")).hasSize(2);
        JsonNode severity = null;
        for (JsonNode p : thread.get("proposals")) {
            assertThat(p.get("message").asString()).isEqualTo(reply.get("id").asString());
            if (p.get("kind").asString().equals("severity")) {
                severity = p;
            }
        }
        assertThat(severity).isNotNull();
        assertThat(thread.has("running")).isFalse();

        // Accept: the user's pending edit, then the export writes it as a human pass
        Api.Response accepted = api.post(
                "/api/edits/{id}/accept", "/api/edits/" + severity.get("id").asString() + "/accept", null);
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(200);
        Api.Response export = api.post("/api/prs/{n}/export", "/api/prs/101/export", null);
        assertThat(export.status()).as(export.body()).isEqualTo(202);
        String exportJob = export.json().get("id").asString();
        awaitEnded(exportJob);
        assertThat(queue.findById(JobId.of(exportJob)).orElseThrow().status().name())
                .isEqualTo("SUCCEEDED");
        assertThat(Files.readString(file)).contains("- human pass @ ").contains("**Severity:** Nit");

        // The history names each step and who took it
        JsonNode events = api.get("/api/findings/{key}/events", "/api/findings/" + key + "/events?limit=500")
                .json();
        List<String> steps = new ArrayList<>();
        for (int i = events.size() - 1; i >= 0; i--) {
            JsonNode e = events.get(i);
            steps.add(e.get("operation").asString() + " "
                    + e.get("actor").get("kind").asString());
        }
        assertThat(steps)
                .containsSubsequence(
                        "MESSAGE_POSTED USER",
                        "PROPOSAL_MADE ASK_JOB",
                        "PROPOSAL_MADE ASK_JOB",
                        "MESSAGE_POSTED ASK_JOB",
                        "PROPOSAL_ACCEPTED USER",
                        "EXPORTED EXPORT_JOB")
                .noneMatch(s -> s.endsWith("UNATTRIBUTED"));
        assertThat(PROXIED.get()).as("requests through a proxy").isZero();

        // A prompt injection: the reply is stored and served as the agent wrote it, the review file untouched
        byte[] reviewBefore = Files.readAllBytes(file);
        scenario("fixtures/fake-claude/scenarios/ask-injection");
        Api.Response injected = api.post(
                "/api/findings/{key}/thread/messages",
                "/api/findings/" + key + "/thread/messages",
                "{\"text\":\"And now?\",\"ask\":true}");
        assertThat(injected.status()).as(injected.body()).isEqualTo(202);
        awaitEnded(injected.json().get("job").get("id").asString());

        Api.Response raw = api.get("/api/findings/{key}/thread", "/api/findings/" + key + "/thread");
        JsonNode last =
                raw.json().get("messages").get(raw.json().get("messages").size() - 1);
        String hostile = mcpArgument("ask-injection", "thread_reply", "/text");
        assertThat(last.get("author").asString()).isEqualTo("AGENT");
        assertThat(last.get("text").asString()).isEqualTo(hostile);
        // JSON with no HTML escaping assumptions: the body carries the text as a JSON string, nothing replaced
        assertThat(raw.body()).contains(JSON.writeValueAsString(hostile));
        assertThat(raw.contentType()).startsWith("application/json");
        assertThat(Files.readAllBytes(file)).isEqualTo(reviewBefore);
        assertThat(PROXIED.get()).as("requests through a proxy").isZero();
    }

    @Test
    void theStartUpSealsTheAskRunsTheLastProcessLeftRunning() {
        // A run of PR 9101 the previous process never finished, on a finding this test's PR does not share
        String job = ids.next();
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("""
                        INSERT INTO ask_run (job_id, pr, finding_key, message_id, head_sha, merge_base, run_dir, model,
                            effort, budget_usd, status, started_at)
                        VALUES (?, 9101, ?, ?, ?, ?, ?, 'claude-opus-5-5', 'medium', 2, 'RUNNING', ?)
                        """)
                .params(
                        job,
                        ids.next(),
                        ids.next(),
                        HEAD.hex(),
                        MERGE_BASE.hex(),
                        ROOT.resolve("runs").resolve(job).toString(),
                        clock.instant().toString())
                .update();

        // What the context does once every bean exists, before the queue starts
        askRequests.afterSingletonsInstantiated();

        assertThat(jdbc.sql("SELECT status || ' ' || reason_code FROM ask_run WHERE job_id = ?")
                        .param(job)
                        .query(String.class)
                        .single())
                .isEqualTo("INTERRUPTED APP_STOPPED");
    }

    private void scenario(String path) throws IOException {
        Files.writeString(SCENARIO, REPO_ROOT.resolve(path).toString());
    }

    private void awaitEnded(String id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (!queue.findById(JobId.of(id)).orElseThrow().status().isTerminal()) {
            assertThat(System.nanoTime()).as("job " + id + " to end").isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    /** The PR synced and its review merged as a review job would, with the file's text kept. */
    private Path seed() throws IOException {
        snapshots.save(new PrSnapshot(
                PR,
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                HEAD,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                new PrContext(
                        PR,
                        "Add build script",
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
        Path file = Files.createDirectories(ROOT.resolve("pr-analysis")).resolve(REVIEW);
        Files.copy(REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success/review.md"), file);
        var view = ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
        JobId review = JobId.of(ids.next());
        FindingsModule.merger(dataSource, ids, AnchorService.create(git, diffs, lines))
                .mergeAndPersist(PR, view, review, Actor.reviewJob(review), EventOperation.MERGED);
        return file;
    }

    private static String findingKey(Api api) {
        JsonNode findings =
                api.get("/api/prs/{n}/findings", "/api/prs/101/findings").json();
        for (JsonNode f : findings) {
            if (f.path("fileId").asString("").equals("101-W1")) {
                return f.get("key").asString();
            }
        }
        throw new AssertionError("no 101-W1 in " + findings);
    }

    /** An argument of a scenario's MCP call, as fake-claude sends it. */
    private static String mcpArgument(String scenario, String tool, String pointer) throws IOException {
        Path own = REPO_ROOT.resolve("fixtures/workflows/scenarios").resolve(scenario);
        Path dir = Files.isDirectory(own)
                ? own
                : REPO_ROOT.resolve("fixtures/fake-claude/scenarios").resolve(scenario);
        for (JsonNode call :
                JSON.readTree(Files.readString(dir.resolve("scenario.json"))).path("mcp_calls")) {
            if (call.get("tool").asString().equals(tool)) {
                return call.path("arguments").at(pointer).asString();
            }
        }
        throw new AssertionError("no " + tool + " in " + scenario);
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
            return Files.createTempDirectory("skeptic-ask-e2e").toRealPath();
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
