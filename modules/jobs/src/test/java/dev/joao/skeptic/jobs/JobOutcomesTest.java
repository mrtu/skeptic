package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.CostLedgerImpl;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.jobs.internal.JobQueueImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** How handlers end jobs (DESIGN §5.2), and the cost ledger and resume that depend on it (DESIGN §5.6). */
class JobOutcomesTest {
    private static final int PR = 100;
    private static final String HEAD = "head1";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final CostLedgerImpl ledger = new CostLedgerImpl(db.dataSource());
    private final JobQueueImpl queue =
            new JobQueueImpl(db.dataSource(), clock, new UlidGenerator(clock, new Random(3)), events, ledger);

    @AfterEach
    void tearDown() {
        queue.close();
        db.close();
    }

    @ParameterizedTest
    @EnumSource(
            value = JobStatus.class,
            names = {"NEEDS_ATTENTION", "ABORTED", "BUDGET_EXCEEDED", "FAILED"})
    void aHandlerEndsItsJobWithTheOutcomeItThrows(JobStatus status) {
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            throw new JobOutcomeException(new JobOutcome(status, "HEAD_MISMATCH: the review is of another head"));
        }));
        queue.start();

        Job job = queue.enqueue(review("{}"));

        Job ended = awaitTerminal(job.id());
        assertThat(ended.status()).isEqualTo(status);
        assertThat(ended.error()).hasValue("HEAD_MISMATCH: the review is of another head");
        assertThat(lastEvent(job.id()).type()).isEqualTo(JobOutcome.eventType(status));
    }

    @Test
    void anOutcomeCanOnlyBeAnEndingWithAReason() {
        assertThatThrownBy(() -> new JobOutcome(JobStatus.SUCCEEDED, "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JobOutcome(JobStatus.CANCELLED, "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JobOutcome.needsAttention(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThat(JobOutcome.budgetExceeded("r").status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(JobOutcome.aborted("r").status()).isEqualTo(JobStatus.ABORTED);
        assertThat(JobOutcome.failed("r").status()).isEqualTo(JobStatus.FAILED);
        assertThat(JobOutcome.eventType(JobStatus.NEEDS_ATTENTION)).isEqualTo("needs-attention");
    }

    enum Ending {
        SUCCEEDS,
        NEEDS_ATTENTION,
        BUDGET_EXCEEDED,
        THROWS,
        CANCELLED
    }

    @ParameterizedTest
    @EnumSource(Ending.class)
    void theCostIsInTheLedgerHoweverTheJobEnds(Ending ending) throws Exception {
        CountDownLatch recorded = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            context.recordCost(new BigDecimal("3.50"), 10, 20, 3, Duration.ofSeconds(1));
            recorded.countDown();
            switch (ending) {
                case SUCCEEDS -> {}
                case NEEDS_ATTENTION -> throw new JobOutcomeException(JobOutcome.needsAttention("lint failed"));
                case BUDGET_EXCEEDED -> throw new JobOutcomeException(JobOutcome.budgetExceeded("over budget"));
                case THROWS -> throw new IllegalStateException("bug");
                case CANCELLED -> Handlers.awaitCancel(context);
            }
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        assertThat(recorded.await(5, TimeUnit.SECONDS)).isTrue();
        if (ending == Ending.CANCELLED) {
            assertThat(queue.cancel(job.id())).isTrue();
        }

        awaitTerminal(job.id());
        assertThat(ledgerRow(job.id())).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("3.50"));
        assertThat(ledger.remainingBudget(OptionalInt.of(PR), HEAD, BigDecimal.TEN))
                .isEqualByComparingTo("26.50");
    }

    @Test
    void aBudgetExceededJobResumesAndItsLedgerRowHoldsTheTotalOfBothAttempts() throws Exception {
        List<Optional<BigDecimal>> budgets = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            budgets.add(context.remainingBudget());
            if (budgets.size() == 1) {
                context.recordCost(new BigDecimal("20.00"), 1, 1, 1, Duration.ofSeconds(1));
                throw new JobOutcomeException(JobOutcome.budgetExceeded("the call reached its budget"));
            }
            // Totals so far, both attempts
            context.recordCost(new BigDecimal("26.00"), 2, 2, 2, Duration.ofSeconds(1));
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        assertThat(awaitTerminal(job.id()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(ledger.remainingBudget(OptionalInt.of(PR), HEAD, BigDecimal.TEN))
                .isEqualByComparingTo("10.00");

        assertThat(queue.resume(job.id())).isTrue();

        Job resumed = awaitTerminal(job.id());
        assertThat(resumed.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(resumed.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("26.00"));
        assertThat(ledgerRow(job.id())).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("26.00"));
        // The context's budget leaves out the job's own spend, which the handler subtracts itself
        assertThat(budgets).hasSize(2);
        assertThat(budgets.get(0)).hasValueSatisfying(b -> assertThat(b).isEqualByComparingTo("30.00"));
        assertThat(budgets.get(1)).hasValueSatisfying(b -> assertThat(b).isEqualByComparingTo("30.00"));
        assertThat(events.after(job.id(), 0).stream().map(JobEvent::type))
                .containsSubsequence("budget-exceeded", "resumed", "started", "succeeded");
    }

    @Test
    void theContextBudgetLeavesOutOnlyTheJobsOwnSpend() throws Exception {
        ledger.setCapFor(PR, new BigDecimal("30.00"));
        Job other = queue.enqueue(review("{\"other\":1}"));
        insertLedger(other.id(), "12.00");
        List<Optional<BigDecimal>> budgets = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            if (job.equals(other.id())) {
                return;
            }
            budgets.add(context.remainingBudget());
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        awaitTerminal(job.id());

        assertThat(budgets)
                .singleElement()
                .satisfies(
                        b -> assertThat(b).hasValueSatisfying(v -> assertThat(v).isEqualByComparingTo("18.00")));
    }

    @Test
    void resumeIsRefusedWhenThePrCapIsSpentAndForJobsThatDidNotRunOutOfBudget() throws Exception {
        ledger.setCapFor(PR, new BigDecimal("5.00"));
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            context.recordCost(new BigDecimal("4.50"), 1, 1, 1, Duration.ofSeconds(1));
            throw new JobOutcomeException(JobOutcome.budgetExceeded("over"));
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        awaitTerminal(job.id());

        assertThat(queue.resume(job.id())).isFalse();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);

        Job queued = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(PR), HEAD, "{}", JobPriority.USER));
        assertThat(queue.resume(queued.id())).isFalse();
    }

    @Test
    void aCancelledJobKeepsItsStatusWhenItsHandlerThenThrowsAnOutcome() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            throw new JobOutcomeException(JobOutcome.needsAttention("too late"));
        }));
        queue.start();
        Job job = queue.enqueue(review("{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(queue.cancel(job.id())).isTrue();

        awaitNoHandler(job);
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(events.after(job.id(), 0).stream().map(JobEvent::type)).doesNotContain("needs-attention");
    }

    /**
     * The handler has returned once a new identical job runs: the queue holds that job back while the cancelled
     * one's handler still runs.
     */
    private void awaitNoHandler(Job job) {
        Enqueued again = queue.submit(review("{}"));
        assertThat(again.created()).isTrue();
        assertThat(again.job().id()).isNotEqualTo(job.id());
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (queue.findById(again.job().id()).orElseThrow().status() == JobStatus.QUEUED) {
            assertThat(System.nanoTime()).isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
        queue.cancel(again.job().id());
    }

    private static EnqueueRequest review(String params) {
        return new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR), HEAD, params, JobPriority.USER);
    }

    private Optional<BigDecimal> ledgerRow(JobId job) {
        return db.jdbc()
                .sql("SELECT cost_usd FROM cost_ledger WHERE job_id = ?")
                .param(job.value())
                .query(BigDecimal.class)
                .optional();
    }

    private void insertLedger(JobId job, String cost) {
        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, 'REVIEW', ?, ?)
                        """)
                .param(PR)
                .param(HEAD)
                .param(job.value())
                .param(new BigDecimal(cost))
                .param(clock.instant().toString())
                .update();
    }

    private JobEvent lastEvent(JobId job) {
        List<JobEvent> all = events.after(job, 0);
        return all.getLast();
    }

    /** Waits for a terminal status: a condition checked in a loop, failing after 5 seconds. */
    private Job awaitTerminal(JobId id) {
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
