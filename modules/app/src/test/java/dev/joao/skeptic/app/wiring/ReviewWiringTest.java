package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.mcp.McpController;
import dev.joao.skeptic.app.mcp.McpProtocol;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.workflows.review.ReplaySource;
import dev.joao.skeptic.workflows.review.ReviewHandler;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.ObjectMapper;

/**
 * The real wiring runs a REVIEW job end to end against fake-claude (through {@code fixtures/workflows/claude}), on a
 * clone of {@code make-repo.sh}, with a passing pre-flight ledger. Afterwards {@code /mcp} refuses the job's token.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ReviewWiringTest.Replays.class)
class ReviewWiringTest {

    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();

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

        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.git.github-url", () -> "https://github.com/example/repo");
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
        registry.add(
                "skeptic.review.claude-path",
                () -> REPO_ROOT.resolve("fixtures/workflows/claude").toString());
        // No skeptic.review.settings-schema: the bundled copy is used, as in the installed app (FIX-6 C1)
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add("skeptic.review.preflight-ledger", ledger::toString);
        // The tools fake-claude's system/init lists, which the start-up check expects exactly
        registry.add(
                "skeptic.review.expected-mcp-tools",
                () -> "mcp__skeptic__plan,mcp__skeptic__source,mcp__skeptic__submit_finding");
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO",
                () -> REPO_ROOT
                        .resolve("fixtures/fake-claude/scenarios/success")
                        .toString());
    }

    /** The recording a sync would have left. Sync can't run here: there is no {@code gh}. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Replays {
        @Bean
        @Primary
        ReplaySource testReplaySource() {
            return (pr, head) -> Optional.of(ROOT.resolve("replay"));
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
    TokenIssuer tokens;

    @Autowired
    ReviewRuns runs;

    @Autowired
    JobsWiring.ProcessOwner[] processOwners;

    @Autowired
    Clock clock;

    @Test
    void reviewIsRegisteredAndSubmissionsAreRecorded() {
        // The review exports pending edits first (WF-3), then runs the review handler
        assertThat(handlers.handler(JobType.REVIEW))
                .get()
                .isInstanceOfSatisfying(
                        dev.joao.skeptic.workflows.export.ExportBeforeReview.class,
                        wrapper -> assertThat(wrapper.review()).isInstanceOf(ReviewHandler.class));
        assertThat(handlers.stages(JobType.REVIEW)).containsExactlyElementsOf(ReviewHandler.STAGES);
        // The review's runner is closed with the app (FIX-5's ProcessOwner hook)
        assertThat(processOwners).isNotEmpty();
    }

    @Test
    void withoutConfiguredToolsTheStartUpCheckExpectsEveryToolTheServerServes() {
        List<String> tools = ReviewWiring.serverTools(mcpPorts, new dev.joao.skeptic.app.mcp.McpJson());

        assertThat(tools)
                .contains("mcp__skeptic__facts", "mcp__skeptic__source", "mcp__skeptic__submit_finding")
                .allSatisfy(t -> assertThat(t).startsWith("mcp__skeptic__"))
                .isSorted()
                .doesNotHaveDuplicates();
        // MCP-3's navigation tools over CodeWiring's beans, and WF-5's plan and unit over the stored plans. No overlay
        // until an OverlayQuery bean exists (APP-7)
        assertThat(tools)
                .containsAll(dev.joao.skeptic.mcp.nav.NavTools.NAV_TOOLS.stream()
                        .map(t -> "mcp__skeptic__" + t)
                        .toList())
                .contains("mcp__skeptic__plan", "mcp__skeptic__unit")
                .doesNotContain("mcp__skeptic__overlay")
                // submit_graph_note is on in full reviews by default (Q4, FIX-38)
                .contains("mcp__skeptic__submit_graph_note")
                .hasSize(12 + dev.joao.skeptic.mcp.nav.NavTools.NAV_TOOLS.size() + 2 + 1);

        McpWiring.Ports readAndSubmit = new McpWiring.Ports(
                snapshots, facts, git, submissions, diffs, new dev.joao.skeptic.app.mcp.RejectingProposalSink());
        assertThat(ReviewWiring.serverTools(readAndSubmit, new dev.joao.skeptic.app.mcp.McpJson()))
                .hasSize(12)
                .doesNotContain("mcp__skeptic__callers");
        McpWiring.Ports missing = new McpWiring.Ports(
                snapshots, facts, git, null, diffs, new dev.joao.skeptic.app.mcp.RejectingProposalSink());
        assertThat(ReviewWiring.serverTools(missing, new dev.joao.skeptic.app.mcp.McpJson()))
                .isEmpty();
    }

    @Autowired
    McpWiring.Ports mcpPorts;

    @Autowired
    dev.joao.skeptic.core.git.GitObjects git;

    @Autowired
    dev.joao.skeptic.core.git.DiffSource diffs;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("submissionSink")
    dev.joao.skeptic.core.finding.SubmissionSink submissions;

    @Test
    void aReviewRunsEndToEndAndMcpRefusesItsTokenAfterwards() throws Exception {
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

        Job job = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR.value()), HEAD.hex(), "{}", JobPriority.USER));
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (!queue.findById(job.id()).orElseThrow().status().isTerminal()) {
            assertThat(System.nanoTime()).as("the review to finish").isLessThan(deadline);
            Thread.sleep(50);
        }
        Job done = queue.findById(job.id()).orElseThrow();
        assertThat(done.status()).as(done.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(ROOT.resolve("pr-analysis/NO-ISSUE_pr_101_review.md"))
                .hasSameBinaryContentAs(REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success/review.md"));
        assertThat(runs.find(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);

        // The token the job wrote to control/mcp.json is refused now the job has ended
        BearerToken used =
                tokenIn(ROOT.resolve("runs").resolve(job.id().value()).resolve("control/mcp.json"));
        assertThat(post(used).getResponse().getStatus()).isEqualTo(401);
        // While a token for the same scope that is still valid is served: the refusal is the revocation
        BearerToken fresh =
                tokens.issue(new ReviewScope(job.id(), PR, MERGE_BASE, HEAD, Set.of()), Duration.ofHours(1));
        assertThat(post(fresh).getResponse().getStatus()).isEqualTo(200);
    }

    private MvcTestResult post(BearerToken token) {
        var request = JSON.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", 1);
        request.put("method", "tools/list");
        var meta = request.putObject("params").putObject("_meta");
        meta.put("io.modelcontextprotocol/protocolVersion", McpProtocol.PROTOCOL_VERSION);
        meta.putObject("io.modelcontextprotocol/clientInfo")
                .put("name", "claude-code")
                .put("version", "2.1.322");
        return mvc.post()
                .uri(McpController.PATH)
                .header("Host", "127.0.0.1:7779")
                .header("Authorization", "Bearer " + token.value())
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(request))
                .exchange();
    }

    private static BearerToken tokenIn(Path mcpJson) throws IOException {
        String header = JSON.readTree(Files.readString(mcpJson, StandardCharsets.UTF_8))
                .at("/mcpServers/skeptic/headers/Authorization")
                .asString();
        assertThat(header).startsWith("Bearer ");
        return new BearerToken(header.substring("Bearer ".length()));
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-review-wiring").toRealPath();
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
