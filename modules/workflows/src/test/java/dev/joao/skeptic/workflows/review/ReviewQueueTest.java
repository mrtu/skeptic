package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static dev.joao.skeptic.workflows.review.ReviewHarness.REREVIEW;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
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
 * gives it the recording, two reviews of one PR run one after the other, and an outcome other than success reaches
 * the job's error text.
 */
class ReviewQueueTest {
    @TempDir
    Path temp;

    private ReviewHarness h;
    private TestDatabase queueDb;
    private JobQueue queue;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
        queueDb = TestDatabase.create(JobsModule.SCHEMA);
        queue = JobsModule.queue(
                queueDb.dataSource(), h.clock, h.ids, h.events, JobsModule.costLedger(queueDb.dataSource()));
        queue.registerHandler(JobType.SYNC, new FakeSync());
        queue.registerHandler(
                JobType.REVIEW,
                h.handler(ReviewSources.jobs(() -> queue), ReviewSources.replays(() -> queue, h.runBase)));
        queue.start();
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
        Job second = review(HEAD.hex(), "{\"again\":true}");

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
                .containsExactly("prepare", "run", "head-check", "lint", "parse", "merge", "promote");
    }

    @Test
    void aReviewThatNeedsAttentionCarriesItsStateInTheJobError() throws Exception {
        h.synced(REREVIEW, MERGE_BASE);
        Job synced = sync(REREVIEW);
        assertThat(synced.status()).isEqualTo(JobStatus.SUCCEEDED);

        Job job = finished(review(REREVIEW.hex(), "{}").id());

        // The queue records every throw as FAILED: the review's own state leads the error text
        assertThat(job.status()).isEqualTo(JobStatus.FAILED);
        assertThat(job.error()).hasValueSatisfying(e -> assertThat(e).startsWith("needs-attention: HEAD_MISMATCH"));
        assertThat(h.runs.find(job.id()).orElseThrow().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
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
