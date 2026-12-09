package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.SkepticApplication;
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
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.review.ReplaySource;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.ObjectMapper;

/**
 * F6-1, the API side: a review interrupted by the app stopping is resumed by {@code POST /api/jobs/{id}/resume} once
 * the app runs again, as after a reinstall in the middle of a review. Two runs of the real app over one
 * {@code skeptic.db}: fake-claude plays {@code slow} (it pauses after its Bash call) until the first app stops, then
 * {@code success} for the {@code --resume} call.
 */
class InterruptedReviewResumeTest {

    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path REPO_ROOT = GitHubFixture.repoRoot();

    @TempDir
    Path root;

    private final HttpClient http = HttpClient.newHttpClient();

    /** The recording a sync would have left. Sync can't run here: there is no {@code gh}. Lite mode, not scanned. */
    static class Replays {
        static volatile Path replay = Path.of("/nonexistent");

        @Bean
        @Primary
        ReplaySource interruptTestReplaySource() {
            return (pr, head) -> Optional.of(replay);
        }
    }

    @Test
    void anInterruptedReviewResumesThroughTheApiAfterARestart() throws Exception {
        String[] args = arguments();
        JobId id;
        try (ConfigurableApplicationContext first = start(args)) {
            synced(first);
            HttpResponse<String> created = post(
                    first,
                    "/api/jobs",
                    "{\"type\":\"REVIEW\",\"pr\":" + PR.value() + ",\"head\":\"" + HEAD.hex() + "\"}");
            assertThat(created.statusCode()).as(created.body()).isEqualTo(202);
            id = JobId.of(JSON.readTree(created.body()).get("id").asString());
            ReviewRuns runs = first.getBean(ReviewRuns.class);
            await(
                    "the session to be stored",
                    () -> runs.find(id).flatMap(ReviewRuns.ReviewRun::sessionId).isPresent());
        }

        try (ConfigurableApplicationContext second = start(args)) {
            JobQueue queue = second.getBean(JobQueue.class);
            assertThat(queue.findById(id).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);

            HttpResponse<String> resumed = post(second, "/api/jobs/" + id.value() + "/resume", "");
            assertThat(resumed.statusCode()).as(resumed.body()).isEqualTo(202);

            await("the resumed review to finish", () -> {
                Job job = queue.findById(id).orElseThrow();
                return job.attempt() > 1 && job.status().isTerminal();
            });
            Job done = queue.findById(id).orElseThrow();
            assertThat(done.status()).as(done.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(second.getBean(ReviewRuns.class).calls(id))
                    .extracting(ReviewRuns.Call::kind)
                    .containsExactly("review", "resume");
            assertThat(root.resolve("pr-analysis/NO-ISSUE_pr_101_review.md")).exists();
        }
    }

    /**
     * F9-3 wiring (FIX-16): the start-up settles the job row of a run whose promoted file changed before it was
     * merged, through {@code JobQueue::settle}, so the job no longer reads as an ordinary failure.
     */
    @Test
    void theStartUpSettlesTheJobOfARunWhosePromotedFileWasSuperseded() throws Exception {
        String[] args = arguments();
        JobId id;
        Path promoted = Files.createDirectories(root.resolve("pr-analysis")).resolve("NO-ISSUE_pr_101_review.md");
        Files.writeString(promoted, "# changed after the promotion\n");
        try (ConfigurableApplicationContext first = start(args)) {
            // No snapshot of PR 9001: the review ends FAILED at once, leaving an ended job row
            JobQueue queue = first.getBean(JobQueue.class);
            id = queue.enqueue(new dev.joao.skeptic.jobs.EnqueueRequest(
                            dev.joao.skeptic.core.job.JobType.REVIEW,
                            java.util.OptionalInt.of(9001),
                            HEAD.hex(),
                            "{}",
                            dev.joao.skeptic.jobs.JobPriority.USER))
                    .id();
            await(
                    "the review to end",
                    () -> queue.findById(id).orElseThrow().status().isTerminal());
            org.springframework.jdbc.core.simple.JdbcClient.create(first.getBean(javax.sql.DataSource.class))
                    .sql("""
                            INSERT OR REPLACE INTO review_run (job_id, pr, head_sha, merge_base, run_dir, status,
                                promoted_path, promoted_sha256, started_at)
                            VALUES (?, 9001, ?, ?, ?, 'INTERRUPTED', ?, ?, '2026-12-09T10:00:00Z')
                            """)
                    .params(
                            id.value(),
                            HEAD.hex(),
                            MERGE_BASE.hex(),
                            root.resolve("runs/gone").toString(),
                            promoted.toString(),
                            "0".repeat(64))
                    .update();
        }

        try (ConfigurableApplicationContext second = start(args)) {
            Job settled = second.getBean(JobQueue.class).findById(id).orElseThrow();
            assertThat(settled.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
            assertThat(settled.error()).hasValueSatisfying(e -> assertThat(e).startsWith("PROMOTED_FILE_CHANGED: "));
        }
    }

    /**
     * Wave M3 review, F16-2: the job a crash between promotion and merge leaves is still {@code RUNNING} when the
     * start-up settles it, before the queue starts and its recovery would make it {@code INTERRUPTED}.
     */
    @Test
    void theStartUpSettlesTheJobACrashLeftRunning() throws Exception {
        String[] args = arguments();
        JobId id;
        Path promoted = Files.createDirectories(root.resolve("pr-analysis")).resolve("NO-ISSUE_pr_101_review.md");
        Files.writeString(promoted, "# changed after the promotion\n");
        try (ConfigurableApplicationContext first = start(args)) {
            JobQueue queue = first.getBean(JobQueue.class);
            id = queue.enqueue(new dev.joao.skeptic.jobs.EnqueueRequest(
                            dev.joao.skeptic.core.job.JobType.REVIEW,
                            java.util.OptionalInt.of(9001),
                            HEAD.hex(),
                            "{}",
                            dev.joao.skeptic.jobs.JobPriority.USER))
                    .id();
            await(
                    "the review to end",
                    () -> queue.findById(id).orElseThrow().status().isTerminal());
            org.springframework.jdbc.core.simple.JdbcClient jdbc =
                    org.springframework.jdbc.core.simple.JdbcClient.create(first.getBean(javax.sql.DataSource.class));
            // What the process killed while the run was promoting leaves: the job and the run both RUNNING
            jdbc.sql("UPDATE job SET status = 'RUNNING', finished_at = NULL, error = NULL WHERE id = ?")
                    .param(id.value())
                    .update();
            jdbc.sql("""
                            INSERT OR REPLACE INTO review_run (job_id, pr, head_sha, merge_base, run_dir, status,
                                promoted_path, promoted_sha256, started_at)
                            VALUES (?, 9001, ?, ?, ?, 'RUNNING', ?, ?, '2026-12-09T10:00:00Z')
                            """)
                    .params(
                            id.value(),
                            HEAD.hex(),
                            MERGE_BASE.hex(),
                            root.resolve("runs/gone").toString(),
                            promoted.toString(),
                            "0".repeat(64))
                    .update();
        }

        try (ConfigurableApplicationContext second = start(args)) {
            Job settled = second.getBean(JobQueue.class).findById(id).orElseThrow();
            assertThat(settled.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
            assertThat(settled.error()).hasValueSatisfying(e -> assertThat(e).startsWith("PROMOTED_FILE_CHANGED: "));
            assertThat(settled.finished()).isPresent();
        }
    }

    private ConfigurableApplicationContext start(String[] args) {
        return new SpringApplicationBuilder(SkepticApplication.class, Replays.class)
                .profiles("test")
                .run(args);
    }

    private String[] arguments() throws IOException {
        Path mainClone = root.resolve("main");
        ProcessResult made = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                REPO_ROOT.resolve("fixtures/git/make-repo.sh").toString(),
                                mainClone.toString())
                        .timeout(Duration.ofMinutes(2))
                        .build());
        assertThat(made.succeeded()).as(made.stderrText()).isTrue();
        Path ledger = root.resolve("preflight.jsonl");
        PreflightLedger.file(ledger)
                .record(new PreflightResult(
                        "2.1.322",
                        CliIdentity.settingsTemplateHash(),
                        true,
                        List.of(new PreflightResult.Check("network", true, "blocked")),
                        RunStatus.SUCCEEDED,
                        0,
                        Instant.parse("2026-12-07T09:00:00Z")));
        Replays.replay = Files.createDirectories(root.resolve("replay"));
        Files.writeString(Replays.replay.resolve("gh.jsonl"), "");

        List<String> args = new ArrayList<>();
        args.add("--server.port=0");
        args.add("--spring.datasource.url=jdbc:sqlite:" + root.resolve("skeptic.db")
                + "?foreign_keys=on&busy_timeout=5000&journal_mode=WAL");
        args.add("--skeptic.data-dir=" + root);
        args.add("--skeptic.git.main-clone=" + mainClone);
        args.add("--skeptic.git.github-url=https://github.com/example/repo");
        args.add("--skeptic.run-root=" + root.resolve("runs"));
        args.add("--skeptic.skill-dir=" + REPO_ROOT.resolve("fixtures/workflows/skill"));
        args.add("--skeptic.review.claude-path=" + REPO_ROOT.resolve("fixtures/workflows/claude"));
        args.add("--skeptic.review.reviews-dir=" + root.resolve("pr-analysis"));
        args.add("--skeptic.review.preflight-ledger=" + ledger);
        args.add("--skeptic.review.user-claude-md=" + root.resolve("no-claude-md"));
        args.add("--skeptic.review.expected-mcp-tools="
                + "mcp__skeptic__plan,mcp__skeptic__source,mcp__skeptic__submit_finding");
        args.add("--skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO="
                + REPO_ROOT.resolve("fixtures/workflows/scenarios/slow"));
        args.add("--skeptic.review.extra-environment.FAKE_CLAUDE_RESUME_SCENARIO="
                + REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success"));
        return args.toArray(String[]::new);
    }

    private HttpResponse<String> post(ConfigurableApplicationContext app, String path, String body)
            throws IOException, InterruptedException {
        String port = app.getEnvironment().getRequiredProperty("local.server.port");
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken())
                .timeout(Duration.ofSeconds(30));
        if (!body.isEmpty()) {
            request.header("Content-Type", "application/json");
        }
        return http.send(
                request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void synced(ConfigurableApplicationContext app) {
        Clock clock = app.getBean(Clock.class);
        PrContext context = new PrContext(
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
                List.of());
        app.getBean(PrSnapshots.class)
                .save(new PrSnapshot(
                        PR,
                        "Add build script",
                        "test-author",
                        "https://github.com/example/repo/pull/101",
                        "master",
                        HEAD,
                        MERGE_BASE,
                        MERGE_BASE,
                        clock.instant(),
                        context));
        app.getBean(FactsStore.class).save(new FactsPack(PR, HEAD, MERGE_BASE, clock.instant(), List.of()));
    }

    private static void await(String what, BooleanSupplier condition) {
        GitHubFixture.await(what, condition);
    }
}
