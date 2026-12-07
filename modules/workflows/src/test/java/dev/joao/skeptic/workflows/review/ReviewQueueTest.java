package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static dev.joao.skeptic.workflows.review.ReviewHarness.REREVIEW;
import static dev.joao.skeptic.workflows.review.ReviewHarness.flag;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The review handler through the real job queue: job rows give it the PR and head, the sync's {@code refs} stage
 * gives it the recording, two reviews of one PR run one after the other, a review that does not succeed ends with its
 * own status (DESIGN §5.2) and its cost in the ledger, and a budget-exceeded review resumes through the queue.
 */
class ReviewQueueTest {
    @TempDir
    Path temp;

    private ReviewHarness h;
    private TestDatabase queueDb;
    private JobQueue queue;
    private CostLedger ledger;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
        queueDb = TestDatabase.create(JobsModule.SCHEMA);
        ledger = JobsModule.costLedger(queueDb.dataSource());
        queue = startQueue();
    }

    /** A queue over the test's database whose review handler runs the harness's current scenarios. */
    private JobQueue startQueue() throws Exception {
        JobQueue started = JobsModule.queue(queueDb.dataSource(), h.clock, h.ids, h.events, ledger);
        started.registerHandler(JobType.SYNC, new FakeSync());
        started.registerHandler(
                JobType.REVIEW,
                h.handler(ReviewSources.jobs(() -> started), ReviewSources.replays(() -> started, h.runBase)));
        started.start();
        return started;
    }

    /** The scenarios are read when the handler's runner is built: a test that changes them restarts the queue. */
    private void restartQueue() throws Exception {
        queue.close();
        queue = startQueue();
    }

    @AfterEach
    void tearDown() {
        queue.close();
        queueDb.close();
        h.close();
    }

    /** A sync that records the head it pinned in its {@code refs} stage and leaves replay data, as WF-1's does. */
    private final class FakeSync implements JobHandler {
        @Override
        public void handle(JobId job, String params, JobContext context) throws Exception {
            // The params carry the head this fake pins, where the real sync fetches it
            CommitSha head = params.contains(REREVIEW.hex()) ? REREVIEW : HEAD;
            context.completeStage(
                    "refs",
                    Optional.of("{\"pr\":101,\"head\":\"" + head.hex() + "\",\"baseTip\":\"" + MERGE_BASE.hex()
                            + "\",\"baseRef\":\"master\",\"stackParents\":[]}"));
            Path replay = Files.createDirectories(h.runBase.resolve(job.value()).resolve("control/replay"));
            Files.writeString(replay.resolve("gh.jsonl"), "");
        }

        @Override
        public boolean isDeterministic() {
            return true;
        }
    }

    private Job sync(CommitSha head) throws InterruptedException {
        Job job = queue.enqueue(new EnqueueRequest(
                JobType.SYNC, OptionalInt.of(PR.value()), "", "{\"head\":\"" + head.hex() + "\"}", JobPriority.USER));
        return finished(job.id());
    }

    private Job review(String head, String params) {
        return queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR.value()), head, params, JobPriority.USER));
    }

    private Job finished(JobId id) throws InterruptedException {
        ReviewHarness.await(
                "job " + id + " to finish",
                Duration.ofSeconds(60),
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        return queue.findById(id).orElseThrow();
    }

    @Test
    void theRecordingOfTheSyncThatPinnedTheHeadIsFound() throws Exception {
        Job sync = sync(HEAD);
        assertThat(sync.status()).isEqualTo(JobStatus.SUCCEEDED);

        ReplaySource replays = ReviewSources.replays(() -> queue, h.runBase);

        assertThat(replays.replayDirectory(PR, HEAD))
                .contains(h.runBase.resolve(sync.id().value()).resolve("control/replay"));
        assertThat(replays.replayDirectory(PR, REREVIEW)).isEmpty();
    }

    @Test
    void twoReviewsOfOnePrRunOneAfterTheOtherThroughTheQueue() throws Exception {
        sync(HEAD);
        Job first = review(HEAD.hex(), "{}");
        Job second = review(HEAD.hex(), "{\"effort\":\"medium\"}");

        Job a = finished(first.id());
        Job b = finished(second.id());

        assertThat(a.status()).as(a.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(b.status()).as(b.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        List<JobEvent> events = h.events.events();
        assertThat(index(events, first.id(), "review-outcome")).isLessThan(index(events, second.id(), "started"));
        assertThat(a.sessionId()).contains("test-session-123");
        assertThat(a.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.05"));
        assertThat(a.model()).contains("claude-opus-5-5");
        assertThat(a.cliVersion()).contains("2.1.322");
        assertThat(queue.stages(first.id()).stream().map(s -> s.stage()).toList())
                .containsExactly("prepare", "run", "head-check", "lint", "parse", "promote", "merge");
    }

    @Test
    void aReviewThatNeedsAttentionEndsNeedsAttentionWithItsCostInTheLedger() throws Exception {
        h.synced(REREVIEW, MERGE_BASE);
        Job synced = sync(REREVIEW);
        assertThat(synced.status()).isEqualTo(JobStatus.SUCCEEDED);

        Job job = finished(review(REREVIEW.hex(), "{}").id());

        assertThat(job.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(job.error()).hasValueSatisfying(e -> assertThat(e).startsWith("HEAD_MISMATCH: Reviewed at head"));
        assertThat(h.runs.find(job.id()).orElseThrow().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        // The success trace's 0.05 USD counts against the PR's cap although the review did not succeed
        assertThat(job.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.05"));
        BigDecimal unlimited = new BigDecimal("1000");
        assertThat(ledger.defaultCap()
                        .subtract(ledger.remainingBudget(OptionalInt.of(PR.value()), REREVIEW.hex(), unlimited)))
                .isEqualByComparingTo("0.05");
    }

    @Test
    void anAbortedReviewEndsAborted() throws Exception {
        h.scenario("mcp-missing");
        restartQueue();
        sync(HEAD);

        Job job = finished(review(HEAD.hex(), "{}").id());

        assertThat(job.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(job.error()).hasValueSatisfying(e -> assertThat(e).startsWith("MCP_NOT_CONNECTED: "));
    }

    @Test
    void aBudgetExceededReviewResumesThroughTheQueueAndSucceeds() throws Exception {
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        restartQueue();
        sync(HEAD);

        Job stopped = finished(review(HEAD.hex(), "{}").id());
        assertThat(stopped.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(stopped.error()).hasValueSatisfying(e -> assertThat(e).contains("Resumable within the PR cost cap"));

        assertThat(queue.resume(stopped.id())).isTrue();
        ReviewHarness.await(
                "the resumed review to start",
                Duration.ofSeconds(60),
                () -> queue.findById(stopped.id()).orElseThrow().attempt() > 1);
        Job resumed = finished(stopped.id());

        assertThat(resumed.status()).as(resumed.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(h.runs.calls(stopped.id())).extracting(ReviewRuns.Call::kind).containsExactly("review", "resume");
        assertThat(flag(h.calls().get(1), "--resume")).contains("test-session-budget-exceeded");
        assertThat(h.target()).hasBinaryContent(ReviewHarness.scenarioReview("resume"));
    }

    @Test
    void aReviewInterruptedByAShutdownResumesThroughTheQueueAfterARestart() throws Exception {
        h.scenario("slow");
        h.resumeScenario("success");
        restartQueue();
        sync(HEAD);
        Job job = review(HEAD.hex(), "{}");
        ReviewHarness.await(
                "the session to be stored",
                Duration.ofSeconds(30),
                () -> h.runs.find(job.id())
                        .flatMap(ReviewRuns.ReviewRun::sessionId)
                        .isPresent());

        // The app stops: the queue marks the job INTERRUPTED and shuts its context down
        queue.close();

        Job interrupted = queue.findById(job.id()).orElseThrow();
        assertThat(interrupted.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(h.runs.find(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);

        queue = startQueue();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(queue.resume(job.id())).isTrue();
        ReviewHarness.await(
                "the resumed review to start",
                Duration.ofSeconds(60),
                () -> queue.findById(job.id()).orElseThrow().attempt() > 1);
        Job resumed = finished(job.id());

        assertThat(resumed.status()).as(resumed.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(h.runs.calls(job.id())).extracting(ReviewRuns.Call::kind).containsExactly("review", "resume");
        assertThat(flag(h.calls().get(1), "--resume")).contains("test-session-123");
        assertThat(flag(h.calls().get(1), "-p")).contains(ReviewHandler.INTERRUPTED_PROMPT);
        assertThat(h.target()).hasBinaryContent(ReviewHarness.scenarioReview("success"));
    }

    private static int index(List<JobEvent> events, JobId job, String type) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).job().equals(job) && events.get(i).type().equals(type)) {
                return i;
            }
        }
        throw new AssertionError("no " + type + " event for " + job);
    }
}
