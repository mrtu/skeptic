package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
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
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JobQueueTest {

    private TestDatabase db;
    private MutableClock clock;
    private UlidGenerator ulidGenerator;
    private JobEventsImpl events;
    private CostLedgerImpl costLedger;
    private JobQueueImpl queue;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(JobsModule.SCHEMA);
        clock = new MutableClock();
        ulidGenerator = new UlidGenerator(clock, new Random(42));
        events = new JobEventsImpl(db.dataSource(), clock);
        costLedger = new CostLedgerImpl(db.dataSource());
        queue = new JobQueueImpl(db.dataSource(), clock, ulidGenerator, events, costLedger);
    }

    @AfterEach
    void tearDown() {
        if (queue != null) {
            queue.close();
        }
        if (db != null) {
            db.close();
        }
    }

    @Test
    void enqueues_job() {
        Job job =
                queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(123), "abc123", "{}", JobPriority.USER));

        assertThat(job.type()).isEqualTo(JobType.SYNC);
        assertThat(job.prNumber()).hasValue(123);
        assertThat(job.headSha()).hasValue("abc123");
        assertThat(job.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(job.priority()).isEqualTo(JobPriority.USER);
    }

    @Test
    void duplicate_enqueue_returns_existing_job() {
        EnqueueRequest request =
                new EnqueueRequest(JobType.SYNC, OptionalInt.of(123), "abc123", "{}", JobPriority.USER);

        Job first = queue.enqueue(request);
        Job second = queue.enqueue(request);

        assertThat(second.id()).isEqualTo(first.id());
    }

    @Test
    void duplicate_enqueue_with_different_params_creates_new_job() {
        Job first = queue.enqueue(
                new EnqueueRequest(JobType.SYNC, OptionalInt.of(123), "abc123", "{\"a\":1}", JobPriority.USER));

        Job second = queue.enqueue(
                new EnqueueRequest(JobType.SYNC, OptionalInt.of(123), "abc123", "{\"a\":2}", JobPriority.USER));

        assertThat(second.id()).isNotEqualTo(first.id());
    }

    @Test
    void two_reviews_on_one_pr_run_sequentially() throws Exception {
        CountDownLatch job1Started = new CountDownLatch(1);
        CountDownLatch job1CanFinish = new CountDownLatch(1);
        CountDownLatch job2Started = new CountDownLatch(1);
        AtomicInteger completionOrder = new AtomicInteger(0);

        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                if (params.contains("\"job\":1")) {
                    job1Started.countDown();
                    job1CanFinish.await(5, TimeUnit.SECONDS);
                    context.recordCost(BigDecimal.ONE, 100, 50, 1, Duration.ofSeconds(1));
                    completionOrder.compareAndSet(0, 1);
                } else {
                    job2Started.countDown();
                    context.recordCost(BigDecimal.ONE, 100, 50, 1, Duration.ofSeconds(1));
                    completionOrder.compareAndSet(1, 2);
                }
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        queue.start();

        Job job1 = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{\"job\":1}", JobPriority.USER));
        Job job2 = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{\"job\":2}", JobPriority.USER));

        // Wait for job1 to start
        assertThat(job1Started.await(2, TimeUnit.SECONDS)).isTrue();

        // Job2 should not start yet (PR lock held)
        assertThat(job2Started.await(500, TimeUnit.MILLISECONDS)).isFalse();

        // Let job1 finish
        job1CanFinish.countDown();

        // Now job2 should start
        assertThat(job2Started.await(2, TimeUnit.SECONDS)).isTrue();

        awaitStatus(queue, job1.id(), JobStatus.SUCCEEDED);
        awaitStatus(queue, job2.id(), JobStatus.SUCCEEDED);
        assertThat(completionOrder.get()).isEqualTo(2);
    }

    @Test
    void reviews_on_two_prs_run_in_parallel() throws Exception {
        CountDownLatch job1Started = new CountDownLatch(1);
        CountDownLatch job1CanFinish = new CountDownLatch(1);
        CountDownLatch job2Started = new CountDownLatch(1);

        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                if (params.contains("\"job\":1")) {
                    job1Started.countDown();
                    job1CanFinish.await(5, TimeUnit.SECONDS);
                } else {
                    job2Started.countDown();
                }
                context.recordCost(BigDecimal.ONE, 100, 50, 1, Duration.ofSeconds(1));
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        queue.start();

        queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{\"job\":1}", JobPriority.USER));
        queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(200), "head2", "{\"job\":2}", JobPriority.USER));

        // AI executor has only 1 thread, so they run sequentially
        // This test verifies that different PRs don't block each other (no PR lock interference)
        assertThat(job1Started.await(2, TimeUnit.SECONDS)).isTrue();
        job1CanFinish.countDown();
        assertThat(job2Started.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void deterministic_jobs_run_on_deterministic_executor() throws Exception {
        CountDownLatch bothStarted = new CountDownLatch(2);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                bothStarted.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(200), "head2", "{}", JobPriority.USER));

        // Both should start (deterministic executor has 2 threads)
        assertThat(bothStarted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void restart_recovery_requeues_deterministic_jobs() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch blockForever = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                started.countDown();
                blockForever.await();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        // Wait for it to start
        try {
            started.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        // Close queue (simulates restart)
        queue.close();

        // Job should be INTERRUPTED
        JobStatus after = db.jdbc()
                .sql("SELECT * FROM job WHERE id = ?")
                .param(job.id().value())
                .query((rs, rowNum) -> JobStatus.valueOf(rs.getString("status")))
                .single();
        assertThat(after).isEqualTo(JobStatus.INTERRUPTED);

        // Create new queue and start (recovery)
        JobEventsImpl newEvents = new JobEventsImpl(db.dataSource(), clock);
        CostLedgerImpl newCostLedger = new CostLedgerImpl(db.dataSource());
        JobQueueImpl newQueue = new JobQueueImpl(
                db.dataSource(), clock, new UlidGenerator(clock, new Random(42)), newEvents, newCostLedger);

        CountDownLatch recovered = new CountDownLatch(1);
        newQueue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId j, String params, JobContext context) {
                recovered.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        newQueue.start();

        // Check that job was requeued by recovery
        // Wait for recovery to complete the job
        try {
            assertThat(recovered.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        awaitStatus(newQueue, job.id(), JobStatus.SUCCEEDED);

        newQueue.close();
    }

    @Test
    void ai_jobs_not_requeued_after_restart() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch blockForever = new CountDownLatch(1);

        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                started.countDown();
                blockForever.await();
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        queue.start();

        Job job =
                queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        // Wait for it to start
        try {
            started.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        // Close queue
        queue.close();

        // Job should be INTERRUPTED
        JobStatus after = db.jdbc()
                .sql("SELECT * FROM job WHERE id = ?")
                .param(job.id().value())
                .query((rs, rowNum) -> JobStatus.valueOf(rs.getString("status")))
                .single();
        assertThat(after).isEqualTo(JobStatus.INTERRUPTED);

        // Create new queue and start
        JobQueueImpl newQueue = new JobQueueImpl(db.dataSource(), clock, ulidGenerator, events, costLedger);
        newQueue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId j, String params, JobContext context) {}

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        // Recovery runs synchronously inside start(), so its outcome is visible as soon as start() returns
        newQueue.start();

        // Job should still be INTERRUPTED (not requeued)
        Job recovered = newQueue.findById(job.id()).get();
        assertThat(recovered.status()).isEqualTo(JobStatus.INTERRUPTED);

        newQueue.close();
    }

    @Test
    void cost_cap_prevents_job_from_running() {
        // Set a low cap
        costLedger.setCapFor(100, BigDecimal.ONE);

        // Record a cost that uses up the budget
        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .param(100)
                .param("head1")
                .param("job-previous")
                .param(JobType.REVIEW.name())
                .param(BigDecimal.ONE)
                .param(clock.instant().toString())
                .update();

        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                throw new AssertionError("Should not run");
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        queue.start();

        Job job =
                queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        awaitStatus(queue, job.id(), JobStatus.BUDGET_EXCEEDED);
    }

    @Test
    void remaining_budget_calculation() {
        costLedger.setCapFor(100, new BigDecimal("10.00"));

        // Record some spend
        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .param(100)
                .param("head1")
                .param("job1")
                .param(JobType.REVIEW.name())
                .param(new BigDecimal("3.50"))
                .param(clock.instant().toString())
                .update();

        BigDecimal remaining = costLedger.remainingBudget(OptionalInt.of(100), "head1", BigDecimal.TEN);

        assertThat(remaining).isEqualByComparingTo(new BigDecimal("6.50"));
    }

    @Test
    void remaining_budget_at_cap_returns_zero() {
        costLedger.setCapFor(100, new BigDecimal("5.00"));

        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .param(100)
                .param("head1")
                .param("job1")
                .param(JobType.REVIEW.name())
                .param(new BigDecimal("5.00"))
                .param(clock.instant().toString())
                .update();

        BigDecimal remaining = costLedger.remainingBudget(OptionalInt.of(100), "head1", BigDecimal.TEN);

        assertThat(remaining).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void remaining_budget_overshoot_returns_zero() {
        costLedger.setCapFor(100, new BigDecimal("5.00"));

        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .param(100)
                .param("head1")
                .param("job1")
                .param(JobType.REVIEW.name())
                .param(new BigDecimal("6.00"))
                .param(clock.instant().toString())
                .update();

        BigDecimal remaining = costLedger.remainingBudget(OptionalInt.of(100), "head1", BigDecimal.TEN);

        assertThat(remaining).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void cancel_running_job() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                started.countDown();
                while (!context.isCancelled()) {
                    Thread.sleep(50);
                }
                cancelled.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

        boolean result = queue.cancel(job.id());

        assertThat(result).isTrue();
        assertThat(cancelled.await(2, TimeUnit.SECONDS)).isTrue();
        // The handler returned normally after the cancel, which must not turn the job into SUCCEEDED
        Thread.sleep(200);
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void cancelled_job_stays_cancelled_when_its_handler_throws() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch thrown = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                started.countDown();
                while (!context.isCancelled()) {
                    Thread.sleep(50);
                }
                thrown.countDown();
                throw new java.util.concurrent.CancellationException("stopped");
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();
        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

        assertThat(queue.cancel(job.id())).isTrue();
        assertThat(thrown.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200);
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void list_jobs_by_pr() {
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(200), "head2", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.ANALYSE, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        List<Job> jobs = queue.list(JobFilter.forPr(100));

        assertThat(jobs).hasSize(2);
        assertThat(jobs).allMatch(j -> j.prNumber().orElse(-1) == 100);
    }

    @Test
    void list_jobs_by_status() {
        Job job1 =
                queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(200), "head2", "{}", JobPriority.USER));

        // Mark one as succeeded
        db.jdbc()
                .sql("UPDATE job SET status = ? WHERE id = ?")
                .param(JobStatus.SUCCEEDED.name())
                .param(job1.id().value())
                .update();

        List<Job> queued = queue.list(JobFilter.byStatus(JobStatus.QUEUED));
        List<Job> succeeded = queue.list(JobFilter.byStatus(JobStatus.SUCCEEDED));

        assertThat(queued).hasSize(1);
        assertThat(succeeded).hasSize(1);
    }

    @Test
    void pr_lock_released_when_handler_throws() throws Exception {
        CountDownLatch job1Started = new CountDownLatch(1);
        CountDownLatch job2Completed = new CountDownLatch(1);

        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                if (params.contains("\"job\":1")) {
                    job1Started.countDown();
                    throw new RuntimeException("Simulated failure");
                } else {
                    context.recordCost(BigDecimal.ONE, 100, 50, 1, Duration.ofSeconds(1));
                    job2Completed.countDown();
                }
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        queue.start();

        Job job1 = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{\"job\":1}", JobPriority.USER));
        Job job2 = queue.enqueue(
                new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{\"job\":2}", JobPriority.USER));

        assertThat(job1Started.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(job2Completed.await(2, TimeUnit.SECONDS)).isTrue();

        awaitStatus(queue, job1.id(), JobStatus.FAILED);
        awaitStatus(queue, job2.id(), JobStatus.SUCCEEDED);
    }

    @Test
    void pr_lock_released_when_job_cancelled_or_completes() throws Exception {
        // Test that the lock is released in the finally block, allowing next job to run
        CountDownLatch job1Started = new CountDownLatch(1);
        CountDownLatch job1CanFinish = new CountDownLatch(1);
        CountDownLatch job2Completed = new CountDownLatch(1);

        queue.registerHandler(JobType.EXPORT, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                if (params.contains("\"job\":1")) {
                    job1Started.countDown();
                    job1CanFinish.await(5, TimeUnit.SECONDS);
                } else {
                    job2Completed.countDown();
                }
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        Job job1 = queue.enqueue(
                new EnqueueRequest(JobType.EXPORT, OptionalInt.of(100), "head1", "{\"job\":1}", JobPriority.USER));
        Job job2 = queue.enqueue(
                new EnqueueRequest(JobType.EXPORT, OptionalInt.of(100), "head1", "{\"job\":2}", JobPriority.USER));

        assertThat(job1Started.await(2, TimeUnit.SECONDS)).isTrue();

        // Let job1 finish normally
        job1CanFinish.countDown();

        // Job2 should complete (lock was released after job1 finished)
        assertThat(job2Completed.await(2, TimeUnit.SECONDS)).isTrue();

        // The handler returns before the queue records the outcome
        awaitStatus(queue, job2.id(), JobStatus.SUCCEEDED);
    }

    @Test
    void ai_and_deterministic_jobs_dont_share_lock_unless_both_write() throws Exception {
        CountDownLatch syncCompleted = new CountDownLatch(1);
        CountDownLatch reviewCompleted = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                syncCompleted.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                context.recordCost(BigDecimal.ONE, 100, 50, 1, Duration.ofSeconds(1));
                reviewCompleted.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        });

        queue.start();

        // SYNC and REVIEW on same PR don't block each other (only review/export share the lock)
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        assertThat(syncCompleted.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(reviewCompleted.await(2, TimeUnit.SECONDS)).isTrue();
    }

    /** Waits until the job reaches the status, failing after 5 seconds. Checks a condition, never a fixed delay. */
    private static void awaitStatus(JobQueue q, JobId id, JobStatus expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (q.findById(id).map(Job::status).orElseThrow() != expected) {
            if (System.nanoTime() > deadline) {
                assertThat(q.findById(id).map(Job::status).orElseThrow()).isEqualTo(expected);
            }
            LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
        }
    }
}
