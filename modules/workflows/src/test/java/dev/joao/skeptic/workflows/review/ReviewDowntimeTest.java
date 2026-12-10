package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static dev.joao.skeptic.workflows.review.ReviewHarness.flag;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.Downtime;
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
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A review whose {@code claude} call loses the network mid-run (JOB-2), through the real queue and fake-claude: it
 * ends {@code INTERRUPTED} with {@code NETWORK_LOST}, never {@code FAILED}, keeps its session and drafts, resumes, and
 * the PR is charged the session's cost once. The down time's clocks are the test's.
 */
class ReviewDowntimeTest {
    private static final BigDecimal UNLIMITED = new BigDecimal("1000");

    @TempDir
    Path temp;

    private ReviewHarness h;
    private TestDatabase queueDb;
    private JobQueue queue;
    private CostLedger ledger;
    private final AtomicLong nanos = new AtomicLong(3_000_000_000L);
    private Downtime downtime;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
        queueDb = TestDatabase.create(JobsModule.SCHEMA);
        ledger = JobsModule.costLedger(queueDb.dataSource());
        downtime = JobsModule.downtime(queueDb.dataSource(), h.clock, nanos::get);
        h.scenario(fixture("network-lost"));
        h.resumeScenario(fixture("network-resume"));
        queue = JobsModule.queue(queueDb.dataSource(), h.clock, h.ids, h.events, ledger, downtime);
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

    /** A scenario of {@code fixtures/jobs/scenarios}, by its absolute path. */
    private static String fixture(String name) {
        return ReviewHarness.repoRoot()
                .resolve("fixtures/jobs/scenarios")
                .resolve(name)
                .toString();
    }

    private final class FakeSync implements JobHandler {
        @Override
        public void handle(JobId job, String params, JobContext context) throws Exception {
            context.completeStage(
                    "refs",
                    Optional.of("{\"pr\":101,\"head\":\"" + HEAD.hex() + "\",\"baseTip\":\"" + MERGE_BASE.hex()
                            + "\",\"baseRef\":\"master\",\"stackParents\":[]}"));
            Path replay = Files.createDirectories(h.runBase.resolve(job.value()).resolve("control/replay"));
            Files.writeString(replay.resolve("gh.jsonl"), "");
        }

        @Override
        public boolean isDeterministic() {
            return true;
        }
    }

    private Job review(JobPriority priority) throws InterruptedException {
        Job sync = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(PR.value()), "", "{}", priority));
        finished(sync.id());
        return queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR.value()), HEAD.hex(), "{}", priority));
    }

    private Job finished(JobId id) throws InterruptedException {
        ReviewHarness.await(
                "job " + id + " to end",
                Duration.ofSeconds(60),
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        return queue.findById(id).orElseThrow();
    }

    private Job succeeded(JobId id) throws InterruptedException {
        ReviewHarness.await(
                "job " + id + " to succeed",
                Duration.ofSeconds(60),
                () -> queue.findById(id).orElseThrow().status() == JobStatus.SUCCEEDED);
        return queue.findById(id).orElseThrow();
    }

    private BigDecimal charged() {
        return ledger.defaultCap().subtract(ledger.remainingBudget(OptionalInt.of(PR.value()), HEAD.hex(), UNLIMITED));
    }

    @Test
    void aNetworkLossMidReviewEndsInterruptedResumesAndIsChargedOnce() throws Exception {
        Job stopped = finished(review(JobPriority.POLLER).id());

        assertThat(stopped.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(stopped.error())
                .hasValueSatisfying(
                        e -> assertThat(e).startsWith("NETWORK_LOST: ").contains("API Error: Connection error."));
        ReviewRuns.ReviewRun run = h.runs.find(stopped.id()).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(run.reasonCode()).contains("NETWORK_LOST");
        assertThat(run.sessionId()).contains("test-session-123");
        assertThat(stopped.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.40"));
        assertThat(charged()).isEqualByComparingTo("0.40");
        assertThat(downtime.recent(5)).extracting(Downtime.SystemEvent::kind).containsExactly(Downtime.NETWORK_LOST);

        assertThat(queue.resume(stopped.id())).isTrue();
        Job resumed = succeeded(stopped.id());

        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(h.runs.calls(stopped.id())).extracting(ReviewRuns.Call::kind).containsExactly("review", "resume");
        assertThat(flag(h.calls().get(1), "--resume")).contains("test-session-123");
        assertThat(flag(h.calls().get(1), "-p")).contains(ReviewHandler.DOWNTIME_PROMPT);
        // The session cost 0.70 in all: 0.40 before the loss and 0.30 after, never 0.40 + 0.70
        assertThat(resumed.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.70"));
        assertThat(charged()).isEqualByComparingTo("0.70");
        assertThat(h.target()).hasBinaryContent(ReviewHarness.scenarioReview(fixture("network-resume")));
    }

    @Test
    void theUsersReviewResumesByItselfOnceTheNetworkCountsAsBack() throws Exception {
        Job stopped = finished(review(JobPriority.USER).id());
        assertThat(stopped.status()).isEqualTo(JobStatus.INTERRUPTED);

        // The network counts as down for five minutes of run time: no resume meanwhile
        LockSupport.parkNanos(Duration.ofMillis(1500).toNanos());
        assertThat(queue.findById(stopped.id()).orElseThrow().attempt()).isEqualTo(1);

        h.clock.advance(Downtime.NETWORK_RETRY);
        nanos.addAndGet(Downtime.NETWORK_RETRY.toNanos());
        Job resumed = succeeded(stopped.id());

        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(charged()).isEqualByComparingTo("0.70");
    }
}
