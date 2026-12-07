package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.security.SessionTokenFilter;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReplaySource;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * FIX-6 C2: a review that reaches its budget ends {@code BUDGET_EXCEEDED} in the queue, with its cost recorded, and
 * {@code POST /api/jobs/{id}/resume} resumes its session to success. fake-claude plays {@code budget-exceeded}, then
 * {@code resume} for the {@code --resume} call.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ReviewWiringResumeTest.Replays.class)
class ReviewWiringResumeTest {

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
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add("skeptic.review.preflight-ledger", ledger::toString);
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add(
                "skeptic.review.expected-mcp-tools",
                () -> "mcp__skeptic__plan,mcp__skeptic__source,mcp__skeptic__submit_finding");
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO",
                () -> REPO_ROOT
                        .resolve("fixtures/fake-claude/scenarios/budget-exceeded")
                        .toString());
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_RESUME_SCENARIO",
                () -> REPO_ROOT.resolve("fixtures/fake-claude/scenarios/resume").toString());
    }

    /** The recording a sync would have left. Sync can't run here: there is no {@code gh}. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Replays {
        @Bean
        @Primary
        ReplaySource resumeTestReplaySource() {
            return (pr, head) -> Optional.of(ROOT.resolve("replay"));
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
    ReviewRuns runs;

    @Autowired
    Clock clock;

    @Test
    void aBudgetExceededReviewResumesThroughTheApiToSuccess() throws Exception {
        synced();
        MvcTestResult created =
                post("/api/jobs", "{\"type\":\"REVIEW\",\"pr\":" + PR.value() + ",\"head\":\"" + HEAD.hex() + "\"}");
        assertThat(created.getResponse().getStatus()).isEqualTo(202);
        JobId id = JobId.of(JSON.readTree(created.getResponse().getContentAsString())
                .get("id")
                .asString());

        Job stopped = await(id, j -> j.status().isTerminal());
        assertThat(stopped.status()).as(stopped.error().orElse("")).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(stopped.error()).hasValueSatisfying(e -> assertThat(e).contains("Resumable within the PR cost cap"));
        // The budget-exceeded trace's 0.5 USD is on the job, so it counts against the PR's cap
        assertThat(stopped.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.5"));
        assertThat(runs.find(id).orElseThrow().sessionId()).contains("test-session-budget-exceeded");

        MvcTestResult resumed = post("/api/jobs/" + id.value() + "/resume", null);
        assertThat(resumed.getResponse().getStatus()).isEqualTo(202);

        Job done = await(id, j -> j.attempt() > 1 && j.status().isTerminal());
        assertThat(done.status()).as(done.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(runs.calls(id)).extracting(ReviewRuns.Call::kind).containsExactly("review", "resume");
        assertThat(ROOT.resolve("pr-analysis/NO-ISSUE_pr_101_review.md"))
                .hasSameBinaryContentAs(REPO_ROOT.resolve("fixtures/fake-claude/scenarios/resume/review.md"));
        JsonNode pr = JSON.readTree(mvc.get()
                .uri("/api/prs/" + PR.value())
                .header("Host", "127.0.0.1:7779")
                .exchange()
                .getResponse()
                .getContentAsString());
        assertThat(pr.get("reviewFilePath").asString())
                .isEqualTo(ROOT.resolve("pr-analysis/NO-ISSUE_pr_101_review.md").toString());
    }

    private MvcTestResult post(String uri, String body) {
        var request = mvc.post()
                .uri(uri)
                .header("Host", "127.0.0.1:7779")
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken());
        return body == null
                ? request.exchange()
                : request.contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private Job await(JobId id, Predicate<Job> done) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (!done.test(queue.findById(id).orElseThrow())) {
            assertThat(System.nanoTime())
                    .as("job " + id + " to reach the expected state")
                    .isLessThan(deadline);
            Thread.sleep(50);
        }
        return queue.findById(id).orElseThrow();
    }

    private void synced() {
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
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-review-resume").toRealPath();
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
