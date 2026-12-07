package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The queue items of the Fable review of wave 3: Errors from handlers (F5-4), the configured cost cap (F5-5),
 * cancel then submit and recovery without a handler (F5-6), resume of interrupted AI jobs and the shutdown flag
 * (F6-1).
 */
class QueueFixesTest {
    private static final int PR = 7;
    private static final String HEAD = "h7";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(9));
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final List<JobQueue> queues = new ArrayList<>();

    @AfterEach
    void tearDown() {
        queues.forEach(JobQueue::close);
        db.close();
    }

    private JobQueue newQueue(CostLedger ledger) {
        JobQueue queue = JobsModule.queue(db.dataSource(), clock, ids, events, ledger);
        queues.add(queue);
        return queue;
    }

    private JobQueue newQueue() {
        return newQueue(JobsModule.costLedger(db.dataSource()));
    }

    // F5-4

    @Test
    void anErrorFromAnAiHandlerFailsTheJobAndTheWorkerRunsTheNextJob() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            if (params.contains("boom")) {
                throw new StackOverflowError("deep");
            }
        }));
        queue.start();

        Job broken = queue.enqueue(review("{\"boom\":1}"));
        Job next = queue.enqueue(review("{}"));

        Job failed = awaitTerminal(queue, broken.id());
        assertThat(failed.status()).isEqualTo(JobStatus.FAILED);
        assertThat(failed.error()).hasValue("StackOverflowError: deep");
        assertThat(lastEvent(broken.id()).type()).isEqualTo("failed");
        assertThat(awaitTerminal(queue, next.id()).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void anErrorFromADeterministicHandlerFailsTheJobAndBothWorkersGoOn() {
        JobQueue queue = newQueue();
        // Each phase needs both workers at once: the two failing jobs throw on different workers, and the two
        // later jobs can only finish if both workers still poll
        CountDownLatch bothFailing = new CountDownLatch(2);
        CountDownLatch bothAfter = new CountDownLatch(2);
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            CountDownLatch phase = params.contains("boom") ? bothFailing : bothAfter;
            phase.countDown();
            assertThat(phase.await(5, TimeUnit.SECONDS)).isTrue();
            if (params.contains("boom")) {
                throw new NoClassDefFoundError("gone");
            }
        }));
        queue.start();

        Job a = queue.enqueue(sync("{\"boom\":1}"));
        Job b = queue.enqueue(sync("{\"boom\":2}"));
        assertThat(awaitTerminal(queue, a.id()).status()).isEqualTo(JobStatus.FAILED);
        assertThat(awaitTerminal(queue, b.id()).status()).isEqualTo(JobStatus.FAILED);

        Job c = queue.enqueue(sync("{\"after\":1}"));
        Job d = queue.enqueue(sync("{\"after\":2}"));
        assertThat(awaitTerminal(queue, c.id()).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(awaitTerminal(queue, d.id()).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    // F5-5

    @Test
    void theLedgerUsesTheCapItIsGiven() {
        CostLedger ledger = JobsModule.costLedger(db.dataSource(), new BigDecimal("10.00"));
        assertThat(ledger.defaultCap()).isEqualByComparingTo("10.00");
        assertThat(ledger.capFor(PR)).isEqualByComparingTo("10.00");
        assertThat(ledger.remainingBudget(OptionalInt.of(PR), HEAD, BigDecimal.TEN))
                .isEqualByComparingTo("10.00");
        assertThat(JobsModule.costLedger(db.dataSource()).defaultCap()).isEqualByComparingTo("30.00");
        assertThatThrownBy(() -> JobsModule.costLedger(db.dataSource(), BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aReviewOverTheConfiguredCapEndsBudgetExceededWhereTheDefaultCapWouldRunIt() {
        JobQueue queue = newQueue(JobsModule.costLedger(db.dataSource(), new BigDecimal("10.00")));
        List<BigDecimal> budgets = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            budgets.add(context.remainingBudget().orElseThrow());
            context.recordCost(new BigDecimal("9.50"), 1, 1, 1, Duration.ofSeconds(1));
        }));
        queue.start();

        Job first = queue.enqueue(review("{}"));
        assertThat(awaitTerminal(queue, first.id()).status()).isEqualTo(JobStatus.SUCCEEDED);
        Job second = queue.enqueue(review("{\"again\":1}"));

        assertThat(awaitTerminal(queue, second.id()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(budgets).singleElement().satisfies(b -> assertThat(b).isEqualByComparingTo("10.00"));
    }

    // F5-6

    @Test
    void aNewRequestAfterACancelCreatesAJobThatRunsOnlyOnceTheCancelledHandlerReturned() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch firstMayReturn = new CountDownLatch(1);
        List<String> order = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            if (firstStarted.getCount() == 1) {
                firstStarted.countDown();
                Handlers.awaitCancel(context);
                firstMayReturn.await();
                order.add("first returned");
                return;
            }
            order.add("ran " + params);
        }));
        queue.start();
        Job first = queue.enqueue(sync("{}"));
        assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(queue.cancel(first.id())).isTrue();

        Enqueued again = queue.submit(sync("{}"));

        assertThat(again.created()).isTrue();
        assertThat(again.job().id()).isNotEqualTo(first.id());
        assertThat(again.job().status()).isEqualTo(JobStatus.QUEUED);
        // The second worker is free and the new job is first in line. A later, different job runs first, so the
        // worker passed over the new one while the cancelled handler still ran
        Job other = queue.enqueue(sync("{\"other\":1}"));
        assertThat(awaitTerminal(queue, other.id()).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(queue.findById(again.job().id()).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);

        firstMayReturn.countDown();

        assertThat(awaitTerminal(queue, again.job().id()).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(order).containsExactly("ran {\"other\":1}", "first returned", "ran {}");
        assertThat(queue.findById(first.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void recoveryLeavesAiJobsInterruptedWhenTheirHandlerIsNotRegistered() {
        JobId interrupted = insert(JobType.REVIEW, JobStatus.INTERRUPTED);
        JobId running = insert(JobType.REVIEW, JobStatus.RUNNING);
        JobId deterministic = insert(JobType.SYNC, JobStatus.RUNNING);

        JobQueue withoutHandlers = newQueue();
        withoutHandlers.start();

        assertThat(withoutHandlers.findById(interrupted).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(withoutHandlers.findById(running).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(withoutHandlers.findById(deterministic).orElseThrow().status())
                .isEqualTo(JobStatus.ABORTED);
        withoutHandlers.close();

        // A later start with the handler can still resume them
        JobQueue withHandler = newQueue();
        withHandler.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {}));
        withHandler.start();
        assertThat(withHandler.resume(interrupted)).isTrue();
        assertThat(awaitTerminal(withHandler, interrupted).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    // F6-1

    @Test
    void anAiJobInterruptedByAShutdownResumesThroughTheQueueWithTheNextAttempt() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        List<Boolean> shuttingDown = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            context.recordCost(new BigDecimal("2.00"), 1, 1, 1, Duration.ofSeconds(1));
            context.setSessionId("session-1");
            started.countDown();
            Handlers.awaitCancel(context);
            shuttingDown.add(context.isShuttingDown());
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        queue.close();

        assertThat(shuttingDown).containsExactly(true);
        Job interrupted = queue.findById(job.id()).orElseThrow();
        assertThat(interrupted.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(interrupted.sessionId()).hasValue("session-1");

        List<Integer> attempts = new CopyOnWriteArrayList<>();
        JobQueue restarted = newQueue();
        restarted.registerHandler(JobType.REVIEW, Handlers.ai((id, params, context) -> {
            attempts.add(restarted.findById(id).orElseThrow().attempt());
            assertThat(context.isShuttingDown()).isFalse();
        }));
        restarted.start();
        assertThat(restarted.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);

        assertThat(restarted.resume(job.id())).isTrue();

        Job resumed = awaitTerminal(restarted, job.id());
        assertThat(resumed.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(attempts).containsExactly(2);
        assertThat(events.after(job.id(), 0).stream().map(JobEvent::type))
                .containsSubsequence("interrupted", "resumed", "started", "succeeded");
        // A second resume of a job that is no longer interrupted is refused
        assertThat(restarted.resume(job.id())).isFalse();
    }

    @Test
    void resumeRefusesInterruptedDeterministicJobsAndInterruptedJobsOverTheCap() {
        JobQueue queue = newQueue(JobsModule.costLedger(db.dataSource(), new BigDecimal("5.00")));
        JobId deterministic = insert(JobType.SYNC, JobStatus.INTERRUPTED);
        JobId spent = insert(JobType.REVIEW, JobStatus.INTERRUPTED);
        JobId succeeded = insert(JobType.REVIEW, JobStatus.SUCCEEDED);
        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, 'REVIEW', 4.50, ?)
                        """)
                .param(PR)
                .param(HEAD)
                .param(spent.value())
                .param(clock.instant().toString())
                .update();

        assertThat(queue.resume(deterministic)).isFalse();
        assertThat(queue.resume(spent)).isFalse();
        assertThat(queue.resume(succeeded)).isFalse();
        assertThat(queue.findById(spent).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(queue.findById(deterministic).orElseThrow().attempt()).isEqualTo(1);
    }

    @Test
    void aUserCancelIsNotAShutdown() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch seen = new CountDownLatch(1);
        List<Boolean> shuttingDown = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            shuttingDown.add(context.isShuttingDown());
            seen.countDown();
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(queue.cancel(job.id())).isTrue();

        assertThat(seen.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(shuttingDown).containsExactly(false);
        // Cancelled is not resumable
        assertThat(queue.resume(job.id())).isFalse();
    }

    private JobId insert(JobType type, JobStatus status) {
        JobId id = JobId.of(ids.next());
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, ?, ?, ?, '{}', ?, ?, 1, ?)
                        """)
                .param(id.value())
                .param(type.name())
                .param(PR)
                .param(HEAD)
                .param(id.value())
                .param(status.name())
                .param(clock.instant().toString())
                .update();
        return id;
    }

    private static EnqueueRequest review(String params) {
        return new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR), HEAD, params, JobPriority.USER);
    }

    private static EnqueueRequest sync(String params) {
        return new EnqueueRequest(JobType.SYNC, OptionalInt.of(PR), HEAD, params, JobPriority.USER);
    }

    private JobEvent lastEvent(JobId job) {
        return events.after(job, 0).getLast();
    }

    /** Waits for a terminal status: a condition checked in a loop, failing after 5 seconds. */
    private static Job awaitTerminal(JobQueue queue, JobId id) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (true) {
            Job job = queue.findById(id).orElseThrow();
            if (job.status().isTerminal()) {
                return job;
            }
            assertThat(System.nanoTime())
                    .as("job %s still %s", id, job.status())
                    .isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }
}
