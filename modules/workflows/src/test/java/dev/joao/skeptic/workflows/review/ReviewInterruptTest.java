package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MODEL;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static dev.joao.skeptic.workflows.review.ReviewHarness.flag;
import static dev.joao.skeptic.workflows.review.ReviewHarness.scenarioReview;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * W3: the app stops mid-review. The session id is stored as soon as {@code system/init} reports it, an interrupted
 * call still records its cost, runs a stopped app left {@code RUNNING} are marked {@code INTERRUPTED} at start-up,
 * and an interrupted run with a session resumes it (DESIGN §5.5).
 */
class ReviewInterruptTest {
    @TempDir
    Path temp;

    private ReviewHarness h;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    @Test
    void theSessionIsStoredWhenSystemInitArrivesNotWhenTheCallEnds() throws Exception {
        h.scenario("slow");
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        Running running = start(h.handler(), job, context);

        ReviewHarness.await(
                "the session to be stored",
                Duration.ofSeconds(30),
                () -> h.runs.find(job).flatMap(ReviewRuns.ReviewRun::sessionId).isPresent());

        assertThat(h.runs.find(job).orElseThrow().sessionId()).contains("test-session-123");
        assertThat(h.runs.calls(job)).as("the call is still running").isEmpty();
        assertThat(context.session()).contains("test-session-123");
        context.cancel();
        assertThat(running.outcome.get(30, TimeUnit.SECONDS).status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void anInterruptedReviewKeepsItsCostAndSessionAndResumesItsSession() throws Exception {
        h.scenario("slow");
        h.resumeScenario("success");
        JobId job = h.job();
        Running running = start(h.handler(), job, new ReviewContext());
        ReviewHarness.await(
                "the session to be stored",
                Duration.ofSeconds(30),
                () -> h.runs.find(job).flatMap(ReviewRuns.ReviewRun::sessionId).isPresent());

        running.thread.interrupt();

        assertThat(running.interrupted.get(60, TimeUnit.SECONDS)).isTrue();
        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(run.reasonCode()).contains("INTERRUPTED");
        assertThat(run.sessionId()).contains("test-session-123");
        assertThat(h.runs.calls(job))
                .as("the stopped call is recorded with what it reported")
                .singleElement()
                .satisfies(c -> assertThat(c.kind()).isEqualTo("review"));
        assertThat(h.tokens.revoked)
                .containsExactlyElementsOf(h.tokens.issued.stream()
                        .map(ReviewHarness.RecordingTokens.Issued::token)
                        .toList());
        assertThat(h.eventTypes(job)).endsWith("review-outcome");

        ReviewOutcome resumed = h.handler().review(job, new ReviewContext());

        assertThat(resumed.status()).isEqualTo(JobStatus.SUCCEEDED);
        List<List<String>> calls = h.calls();
        assertThat(calls).hasSize(2);
        assertThat(flag(calls.get(1), "--resume")).contains("test-session-123");
        assertThat(flag(calls.get(1), "-p")).contains(ReviewHandler.INTERRUPTED_PROMPT);
        assertThat(h.runs.calls(job)).extracting(ReviewRuns.Call::kind).containsExactly("review", "resume");
        assertThat(h.target()).hasBinaryContent(scenarioReview("success"));
        BearerToken fresh = h.tokens.issued.getLast().token();
        assertThat(h.tokenOf(job)).isEqualTo(fresh);
        assertThat(h.tokens.validate(fresh)).isEmpty();
    }

    @Test
    void aCancelFromTheQueueShuttingDownIsAnInterruptionThatResumes() throws Exception {
        h.scenario("slow");
        h.resumeScenario("success");
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        ReviewHandler handler = h.handler();
        Running running = start(handler, job, context);
        ReviewHarness.await(
                "the session to be stored",
                Duration.ofSeconds(30),
                () -> h.runs.find(job).flatMap(ReviewRuns.ReviewRun::sessionId).isPresent());

        // JobQueue.close: the job's row becomes INTERRUPTED, then its context is shut down. The handler reads the
        // context's flag, not the row
        context.shutDown();

        ReviewOutcome outcome = running.outcome.get(60, TimeUnit.SECONDS);
        assertThat(outcome.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(h.runs.calls(job))
                .singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo("CANCELLED"));

        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(flag(h.calls().get(1), "-p")).contains(ReviewHandler.INTERRUPTED_PROMPT);
    }

    /**
     * F9-2: the queue marks the job INTERRUPTED as it closes, before the handler returns. A shutdown that lands after
     * the promotion doesn't stop the merge, so the review tells the queue its own outcome is reached and the job
     * ends SUCCEEDED, as its run row says, not INTERRUPTED with nothing to resume.
     */
    @Test
    void aShutdownAfterThePromotionLetsTheJobEndWithTheReviewsOwnOutcome() throws Exception {
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        context.after("promote", context::shutDown);

        h.handler().handle(job, "", context);

        assertThat(context.isShuttingDown()).isTrue();
        assertThat(context.hasReachedOutcome()).isTrue();
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(h.runs.find(job).orElseThrow().promotedPath()).contains(h.target());
    }

    @Test
    void aShutdownBeforeTheRunEndsIsAnInterruptionTheQueueKeeps() throws Exception {
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        context.after("prepare", context::shutDown);

        h.handler().handle(job, "", context);

        assertThat(context.hasReachedOutcome()).isFalse();
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    @Test
    void aCancelByTheUserIsACancelThatDoesNotResume() throws Exception {
        h.scenario("slow");
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        ReviewHandler handler = h.handler();
        Running running = start(handler, job, context);
        ReviewHarness.await(
                "the session to be stored",
                Duration.ofSeconds(30),
                () -> h.runs.find(job).flatMap(ReviewRuns.ReviewRun::sessionId).isPresent());

        h.status(job, JobStatus.CANCELLED);
        context.cancel();

        assertThat(running.outcome.get(60, TimeUnit.SECONDS).status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(handler.review(job, new ReviewContext()).reasonCode()).contains("ALREADY_RAN");
    }

    @Test
    void aRunStoppedByClosingTheRunnerIsAnInterruption() throws Exception {
        h.scenario("slow");
        JobId job = h.job();
        ReviewHarness.Built built = h.built();
        Running running = start(built.handler(), job, new ReviewContext());
        ReviewHarness.await(
                "the session to be stored",
                Duration.ofSeconds(30),
                () -> h.runs.find(job).flatMap(ReviewRuns.ReviewRun::sessionId).isPresent());

        built.runner().close();

        ReviewOutcome outcome = running.outcome.get(60, TimeUnit.SECONDS);
        assertThat(outcome.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(h.runs.calls(job))
                .singleElement()
                .satisfies(c -> assertThat(c.reasonCode()).contains("RUNNER_CLOSED"));
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    @Test
    void runsAStoppedAppLeftRunningAreMarkedInterruptedAtStartUp() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId left = h.job();
        started(repository, left);
        repository.recordSession(left, "session-left-running");
        JobId done = h.job();
        started(repository, done);
        repository.finish(done, ReviewOutcome.succeeded(), h.clock.instant());
        ReviewHandler handler = h.handler();

        assertThat(handler.markInterruptedRuns()).isEqualTo(1);

        ReviewRuns.ReviewRun run = h.runs.find(left).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(run.reasonCode()).contains("APP_STOPPED");
        assertThat(run.finishedAt()).contains(h.clock.instant());
        assertThat(run.sessionId()).contains("session-left-running");
        assertThat(h.runs.find(done).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(handler.markInterruptedRuns()).isZero();
    }

    @Test
    void anInterruptedRunWithoutASessionCannotResume() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId job = h.job();
        started(repository, job);
        ReviewHandler handler = h.handler();
        handler.markInterruptedRuns();

        ReviewOutcome outcome = handler.review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("NO_SESSION");
        assertThat(h.calls()).isEmpty();
        assertThat(h.tokens.issued).isEmpty();
    }

    private void started(ReviewRunRepository repository, JobId job) {
        repository.start(
                job,
                PR,
                HEAD,
                MERGE_BASE,
                h.runDir(job),
                Optional.empty(),
                Optional.empty(),
                MODEL,
                "high",
                h.clock.instant());
    }

    /** A review on its own thread, so the test can interrupt it the way a stopping app would. */
    private record Running(
            Thread thread, CompletableFuture<ReviewOutcome> outcome, CompletableFuture<Boolean> interrupted) {}

    private static Running start(ReviewHandler handler, JobId job, ReviewContext context) {
        CompletableFuture<ReviewOutcome> outcome = new CompletableFuture<>();
        CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                outcome.complete(handler.review(job, context));
                interrupted.complete(false);
            } catch (InterruptedException e) {
                interrupted.complete(true);
                outcome.completeExceptionally(e);
            } catch (RuntimeException e) {
                interrupted.completeExceptionally(e);
                outcome.completeExceptionally(e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        return new Running(thread, outcome, interrupted);
    }
}
