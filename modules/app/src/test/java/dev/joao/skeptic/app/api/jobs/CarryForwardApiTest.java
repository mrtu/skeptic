package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.carry.CarryForwardHandler;
import dev.joao.skeptic.workflows.rebase.SqliteRebaseVerdicts;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * {@code POST /api/jobs} with {@code CARRY_FORWARD} (UX §3.3) through the real wiring: the session token, the 400s on
 * params, and a carry of the fixture repository's rebase-only head that writes the review file in
 * {@code skeptic.review.reviews-dir}, linted by the stub skill of {@code fixtures/workflows/skill}.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CarryForwardApiTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha REBASED = CommitSha.of("4f8b569e6a78e428133e7df8104d73f2fe2499b5");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
        registry.add("skeptic.git.main-clone", () -> fixtureRepo().toString());
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobHandlers handlers;

    @Autowired
    JobQueue queue;

    @Autowired
    JobEventStream events;

    @Autowired
    PrSnapshots snapshots;

    @Autowired
    RebaseVerdicts verdicts;

    @Test
    void theCarryForwardHandlerAndTheSqliteVerdictsAreWired() {
        assertThat(handlers.handler(JobType.CARRY_FORWARD)).containsInstanceOf(CarryForwardHandler.class);
        assertThat(handlers.stages(JobType.CARRY_FORWARD))
                .containsExactly(CarryForwardHandler.PROMOTE, CarryForwardHandler.ANCHORS);
        assertThat(verdicts).isInstanceOf(SqliteRebaseVerdicts.class);
    }

    @Test
    void aCarryForwardWithParamsOrWithoutAPrIsRefused() {
        Api api = new Api(mvc);

        Api.Response withParams =
                api.post("/api/jobs", "/api/jobs", "{\"type\":\"CARRY_FORWARD\",\"pr\":101,\"params\":{\"to\":\"x\"}}");
        Api.Response withoutPr = api.post("/api/jobs", "/api/jobs", "{\"type\":\"CARRY_FORWARD\"}");

        assertThat(withParams.status()).isEqualTo(400);
        assertThat(withParams.json().get("detail").asString()).contains("takes no params");
        assertThat(withoutPr.status()).isEqualTo(400);
        assertThat(withoutPr.json().get("detail").asString()).contains("needs pr");
    }

    @Test
    void aCarryForwardNeedsTheSessionToken() {
        assertThat(new Api(mvc).withoutSession(HttpMethod.POST, "/api/jobs", "{\"type\":\"CARRY_FORWARD\",\"pr\":101}"))
                .isEqualTo(403);
    }

    @Test
    void aReviewContextOverTheLimitIsRefused() {
        Api.Response response = new Api(mvc)
                .post(
                        "/api/jobs",
                        "/api/jobs",
                        "{\"type\":\"REVIEW\",\"pr\":101,\"params\":{\"context\":\"" + "x".repeat(2_001) + "\"}}");

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().get("detail").asString()).contains("2,000");
    }

    @Test
    void aCarryForwardJobMovesTheReviewToTheRebaseOnlyHead() throws Exception {
        Path file = Files.createDirectories(ROOT.resolve("pr-analysis")).resolve("NO-ISSUE_pr_101_review.md");
        Files.copy(REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success/review.md"), file);
        snapshots.save(snapshot(REBASED));
        verdicts.record(new RebaseRecord(PR, HEAD, REBASED, RebaseResult.REBASE_ONLY, Instant.now()));

        Api.Response created = new Api(mvc).post("/api/jobs", "/api/jobs", "{\"type\":\"CARRY_FORWARD\",\"pr\":101}");

        assertThat(created.status()).isEqualTo(202);
        JobId id = JobId.of(created.json().get("id").asString());
        Job done = awaitEnd(id);
        assertThat(done.status()).as(done.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(Files.readString(file))
                .contains("| Reviewed at head | `" + REBASED.hex() + "` |")
                .contains("- human pass @ `4f8b569e6a`")
                .contains("| 101-W1 | Open | Carried forward: rebase only (rebase_check.sh found the same changes,"
                        + " `96c6d84` → `4f8b569`) |");
        assertThat(done.cost()).isEmpty();
        assertThat(events.after(id, 0).stream().map(JobEvent::type)).contains("carry-started", "carry-outcome");
    }

    private Job awaitEnd(JobId id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            Optional<Job> job = queue.findById(id);
            if (job.isPresent() && job.get().status().isTerminal()) {
                return job.get();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("job " + id + " never ended");
    }

    private static PrSnapshot snapshot(CommitSha head) {
        return new PrSnapshot(
                PR,
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                MERGE_BASE,
                MERGE_BASE,
                Instant.now(),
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
                        List.of()));
    }

    private static synchronized Path fixtureRepo() {
        Path repo = ROOT.resolve("repo");
        if (Files.isDirectory(repo)) {
            return repo;
        }
        ProcessResult result = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                REPO_ROOT.resolve("fixtures/git/make-repo.sh").toString(),
                                repo.toString())
                        .timeout(Duration.ofMinutes(2))
                        .build());
        assertThat(result.succeeded()).as(result.stderrText()).isTrue();
        return repo;
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-carry-api").toRealPath();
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
