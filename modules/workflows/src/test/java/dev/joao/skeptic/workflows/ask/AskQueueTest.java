package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobRefusedException;
import dev.joao.skeptic.jobs.JobsModule;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The ask handler through the real queue (THR-4): a reply runs on its own lane while a review holds the AI lane, two
 * replies never run at once, the limits of one per finding and three per PR are the queue's, and a shutdown leaves a
 * running ask {@code INTERRUPTED} with the thread told.
 */
class AskQueueTest {
    @TempDir
    Path temp;

    private AskHarness h;
    private JobQueue queue;
    private final List<FindingKey> findings = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        h = new AskHarness(temp);
        FindingKey first = h.reviewed();
        findings.add(first);
        messages.add(h.userMessage(first, "Is this right?", Optional.empty()));
        for (int n = 2; n <= 4; n++) {
            FindingKey key = FindingKey.of(h.ids.next());
            String fileId = "101-W" + n;
            History.seed(
                    h.db.dataSource(),
                    jdbc -> jdbc.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin,
                                status)
                            VALUES (?, 101, ?, 'W', 'WARNING', 'Another finding', 'BOTH', 'OPEN')
                            """).param(key.value()).param(fileId).update());
            findings.add(key);
            messages.add(h.userMessage(key, "And this one?", Optional.empty()));
        }
        queue = JobsModule.queue(
                h.db.dataSource(),
                h.clock,
                new UlidGenerator(h.clock, new Random(41)),
                JobsModule.events(h.db.dataSource(), h.clock),
                JobsModule.costLedger(h.db.dataSource()));
        h.lookup = queue::findById;
    }

    @AfterEach
    void tearDown() {
        queue.close();
        h.close();
    }

    private EnqueueRequest ask(int n) {
        return new EnqueueRequest(
                JobType.ASK,
                OptionalInt.of(AskHarness.PR.value()),
                AskHarness.HEAD.hex(),
                new AskParams(findings.get(n), messages.get(n)).toJson(),
                JobPriority.USER);
    }

    private static JobHandler blockingReview(CountDownLatch started, CountDownLatch release) {
        return new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                started.countDown();
                while (!release.await(20, TimeUnit.MILLISECONDS) && !context.isCancelled()) {
                    // A review of twenty minutes, held on the AI lane
                }
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        };
    }

    @Test
    void aReplyRunsAndFinishesWhileAReviewHoldsTheAiLane() throws Exception {
        CountDownLatch reviewStarted = new CountDownLatch(1);
        CountDownLatch releaseReview = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, blockingReview(reviewStarted, releaseReview));
        queue.registerHandler(JobType.ASK, h.handler());
        queue.start();
        JobId review = queue.enqueue(new EnqueueRequest(
                        JobType.REVIEW,
                        OptionalInt.of(AskHarness.PR.value()),
                        AskHarness.HEAD.hex(),
                        "{}",
                        JobPriority.USER))
                .id();
        assertThat(reviewStarted.await(10, TimeUnit.SECONDS)).isTrue();

        JobId reply = queue.enqueue(ask(0)).id();

        assertThat(await(reply).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(queue.findById(review).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
        assertThat(h.thread(findings.get(0)).getLast().author()).isEqualTo(Author.agent());
        // Charged to the PR head, as the review is
        assertThat(queue.findById(reply).orElseThrow().cost())
                .hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.09"));
        releaseReview.countDown();
        assertThat(await(review).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void aSecondReplyWaitsAFourthIsRefusedAndAShutdownInterruptsTheRunningOne() throws Exception {
        h.scenario("ask-slow");
        queue.registerHandler(JobType.ASK, h.handler());
        queue.start();

        JobId first = queue.enqueue(ask(0)).id();
        awaitStatus(first, JobStatus.RUNNING);
        JobId second = queue.enqueue(ask(1)).id();
        queue.enqueue(ask(2));
        LockSupport.parkNanos(Duration.ofMillis(500).toNanos());

        assertThat(queue.findById(second).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        assertThatThrownBy(() -> queue.submit(ask(3)))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.ASK_QUEUE_FULL));
        String again = h.userMessage(findings.get(2), "Another question on it.", Optional.empty());
        assertThatThrownBy(() -> queue.submit(new EnqueueRequest(
                        JobType.ASK,
                        OptionalInt.of(AskHarness.PR.value()),
                        AskHarness.HEAD.hex(),
                        new AskParams(findings.get(2), again).toJson(),
                        JobPriority.USER)))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.ASK_RUNNING));

        assertThat(queue.cancel(first)).isTrue();
        assertThat(await(first).status()).isEqualTo(JobStatus.CANCELLED);
        awaitStatus(second, JobStatus.RUNNING);
        queue.close();

        assertThat(queue.findById(second).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(queue.resume(second)).isFalse();
        ThreadMessage told = h.thread(findings.get(0)).getLast();
        assertThat(told.author()).isEqualTo(Author.system());
        assertThat(told.text()).contains("(CANCELLED)");
        ThreadMessage interrupted = h.thread(findings.get(1)).getLast();
        assertThat(interrupted.author()).isEqualTo(Author.system());
        assertThat(interrupted.text()).contains("(INTERRUPTED)", "not resumed");
    }

    private Job await(JobId id) {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            Job job = queue.findById(id).orElseThrow();
            if (job.status().isTerminal()) {
                return job;
            }
            assertThat(System.nanoTime())
                    .as("job %s still %s", id, job.status())
                    .isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(20).toNanos());
        }
    }

    private void awaitStatus(JobId id, JobStatus status) {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (queue.findById(id).orElseThrow().status() != status) {
            assertThat(System.nanoTime()).as("job %s never %s", id, status).isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(20).toNanos());
        }
    }
}
