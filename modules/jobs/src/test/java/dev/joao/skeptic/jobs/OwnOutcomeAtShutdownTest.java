package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The Fable review of wave 4 (F9-2): the queue marks a running job {@code INTERRUPTED} when it closes, before the
 * handler returns. A handler that then reaches an outcome of its own (a review whose file was promoted and merged)
 * says so through {@link JobContext#outcomeReached()}, and the job ends with that outcome, not as a resumable
 * {@code INTERRUPTED} whose resume can only fail. A handler that just stops stays {@code INTERRUPTED}, and a user's
 * cancel still wins.
 */
class OwnOutcomeAtShutdownTest {
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final JobQueue queue = JobsModule.queue(
            db.dataSource(),
            clock,
            new UlidGenerator(clock, new Random(11)),
            events,
            JobsModule.costLedger(db.dataSource()));

    @AfterEach
    void tearDown() {
        queue.close();
        db.close();
    }

    @Test
    void aHandlerThatFinishesItsWorkDuringAShutdownEndsTheJobSucceeded() throws Exception {
        Job job = runUntilShutdown((context) -> context.outcomeReached());

        Job ended = queue.findById(job.id()).orElseThrow();
        assertThat(ended.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(ended.error()).isEmpty();
        assertThat(events.after(job.id(), 0).stream().map(JobEvent::type))
                .containsSubsequence("started", "interrupted", "succeeded");
    }

    @Test
    void aHandlerThatEndsNeedsAttentionDuringAShutdownKeepsThatOutcome() throws Exception {
        Job job = runUntilShutdown(context -> {
            context.outcomeReached();
            throw new JobOutcomeException(JobOutcome.needsAttention("LINT_FAILED: lint failed after one repair"));
        });

        Job ended = queue.findById(job.id()).orElseThrow();
        assertThat(ended.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(ended.error()).hasValue("LINT_FAILED: lint failed after one repair");
        assertThat(queue.resume(job.id()))
                .as("not resumable: it ended on its own")
                .isFalse();
    }

    @Test
    void aHandlerThatOnlyStopsStaysInterruptedAndResumable() throws Exception {
        Job job = runUntilShutdown(context -> {
            throw new JobOutcomeException(JobOutcome.failed("the run was killed by the shutdown"));
        });

        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    @Test
    void aUsersCancelStillWinsOverAnOutcomeTheHandlerReachesAfterIt() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((id, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            context.outcomeReached();
            returned.countDown();
        }));
        queue.start();
        Job job = queue.enqueue(review());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(queue.cancel(job.id())).isTrue();

        assertThat(returned.await(5, TimeUnit.SECONDS)).isTrue();
        queue.close();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @FunctionalInterface
    private interface AfterShutdown {
        void run(JobContext context) throws Exception;
    }

    /** Starts a review job, closes the queue while it runs, and lets the handler end with {@code then}. */
    private Job runUntilShutdown(AfterShutdown then) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((id, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            assertThat(context.isShuttingDown()).isTrue();
            then.run(context);
        }));
        queue.start();
        Job job = queue.enqueue(review());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        // close() returns once the handler has returned and the job has ended
        queue.close();
        return job;
    }

    private static EnqueueRequest review() {
        return new EnqueueRequest(JobType.REVIEW, OptionalInt.of(7), "h7", "{}", JobPriority.USER);
    }
}
