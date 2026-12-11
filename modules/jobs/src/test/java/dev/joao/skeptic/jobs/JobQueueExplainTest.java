package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The {@code EXPLAIN} job on the ask lane (AI-9): it runs beside a review, at most one per PR is queued or running,
 * refused atomically with {@link JobQueue#EXPLAIN_RUNNING}, it never counts against the ask limits, and it is never
 * resumed.
 */
class JobQueueExplainTest {
    private static final int PR = 41;
    private static final String HEAD = "h41";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T10:00:00Z"));
    private final AtomicLong nanos = new AtomicLong(5_000_000_000L);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(41));
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final Downtime downtime = JobsModule.downtime(db.dataSource(), clock, nanos::get);
    private final List<JobQueue> queues = new ArrayList<>();

    @AfterEach
    void tearDown() {
        queues.forEach(JobQueue::close);
        db.close();
    }

    private JobQueue newQueue() {
        JobQueue queue =
                JobsModule.queue(db.dataSource(), clock, ids, events, JobsModule.costLedger(db.dataSource()), downtime);
        queues.add(queue);
        return queue;
    }

    private static EnqueueRequest explain(int pr, String request) {
        return new EnqueueRequest(
                JobType.EXPLAIN, OptionalInt.of(pr), HEAD, "{\"request\":\"" + request + "\"}", JobPriority.USER);
    }

    private static EnqueueRequest ask(String finding, String message) {
        return new EnqueueRequest(
                JobType.ASK,
                OptionalInt.of(PR),
                HEAD,
                "{\"target\":\"FINDING\",\"finding\":\"" + finding + "\",\"message\":\"" + message + "\"}",
                JobPriority.USER);
    }

    @Test
    void anExplainRunsWhileAReviewRuns() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch reviewStarted = new CountDownLatch(1);
        CountDownLatch releaseReview = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            reviewStarted.countDown();
            assertThat(releaseReview.await(10, TimeUnit.SECONDS)).isTrue();
        }));
        queue.registerHandler(JobType.EXPLAIN, Handlers.ai((job, params, context) -> {}));
        queue.start();

        JobId review = queue.enqueue(
                        new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR), HEAD, "{}", JobPriority.USER))
                .id();
        assertThat(reviewStarted.await(5, TimeUnit.SECONDS)).isTrue();
        JobId explain = queue.enqueue(explain(PR, "r1")).id();

        assertThat(awaitTerminal(queue, explain).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(queue.findById(review).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
        releaseReview.countDown();
        awaitTerminal(queue, review);
    }

    @Test
    void aSecondExplainOfThePrIsRefusedWhileTheFirstIsQueuedOrRunning() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        queue.registerHandler(JobType.EXPLAIN, Handlers.ai((job, params, context) -> {
            if (params.contains("r1")) {
                started.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            }
        }));

        // Queued, not started yet
        JobId first = queue.enqueue(explain(PR, "r1")).id();
        assertThatThrownBy(() -> queue.submit(explain(PR, "r2")))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.EXPLAIN_RUNNING))
                .hasMessageContaining(first.value());

        queue.start();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        // Running
        assertThatThrownBy(() -> queue.submit(explain(PR, "r3")))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.EXPLAIN_RUNNING));
        // Another PR is free
        assertThat(queue.submit(explain(PR + 1, "r4")).created()).isTrue();

        release.countDown();
        awaitTerminal(queue, first);
        assertThat(queue.submit(explain(PR, "r5")).created()).isTrue();
    }

    @Test
    void theSameExplainSubmittedTwiceIsTheSameJobNotARefusal() {
        JobQueue queue = newQueue();
        Enqueued first = queue.submit(explain(PR, "r1"));
        Enqueued again = queue.submit(explain(PR, "r1"));
        assertThat(again.created()).isFalse();
        assertThat(again.job().id()).isEqualTo(first.job().id());
    }

    @Test
    void concurrentSubmitsLetOnlyOneExplainIn() throws Exception {
        JobQueue queue = newQueue();
        int threads = 8;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String request = "c" + i;
                results.add(pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        queue.submit(explain(PR, request));
                        return true;
                    } catch (JobRefusedException e) {
                        assertThat(e.code()).isEqualTo(JobQueue.EXPLAIN_RUNNING);
                        return false;
                    }
                }));
            }
            int accepted = 0;
            for (Future<Boolean> result : results) {
                accepted += result.get(10, TimeUnit.SECONDS) ? 1 : 0;
            }
            assertThat(accepted).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void explainsAndAsksDoNotCountAgainstEachOther() {
        JobQueue queue = newQueue();
        for (int i = 1; i <= JobQueue.MAX_ASKS_PER_PR; i++) {
            queue.submit(ask("01JF5Q7A0000000000000F1ND" + i, "01JF5Q7A0000000000000MSG0" + i));
        }
        assertThat(queue.submit(explain(PR, "r1")).created()).isTrue();
        assertThatThrownBy(() -> queue.submit(ask("01JF5Q7A0000000000000F1ND9", "01JF5Q7A0000000000000MSG09")))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.ASK_QUEUE_FULL));
    }

    @Test
    void theBinderRunsInTheJobsTransactionBeforeAnyWorkerSeesTheJob() throws Exception {
        JobQueue queue = newQueue();
        java.util.concurrent.atomic.AtomicReference<String> seen = new java.util.concurrent.atomic.AtomicReference<>();
        queue.registerHandler(JobType.EXPLAIN, Handlers.ai((job, params, context) -> {
            seen.set(org.springframework.jdbc.core.simple.JdbcClient.create(db.dataSource())
                    .sql("SELECT value FROM bound WHERE job = ?")
                    .param(job.value())
                    .query(String.class)
                    .optional()
                    .orElse("unbound"));
        }));
        org.springframework.jdbc.core.simple.JdbcClient.create(db.dataSource())
                .sql("CREATE TABLE bound (job TEXT PRIMARY KEY, value TEXT)")
                .update();
        queue.start();

        JobId job = queue.submit(explain(PR, "r1"), id -> {
                    // Slow on purpose: a worker that could see the job now would run it unbound
                    LockSupport.parkNanos(Duration.ofMillis(300).toNanos());
                    org.springframework.jdbc.core.simple.JdbcClient.create(db.dataSource())
                            .sql("INSERT INTO bound (job, value) VALUES (?, 'bound')")
                            .param(id.value())
                            .update();
                })
                .job()
                .id();

        assertThat(awaitTerminal(queue, job).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(seen.get()).isEqualTo("bound");
    }

    @Test
    void aBinderThatThrowsStoresNoJob() {
        JobQueue queue = newQueue();

        assertThatThrownBy(() -> queue.submit(explain(PR, "r1"), id -> {
                    throw new IllegalStateException("not free to bind");
                }))
                .hasMessageContaining("not free to bind");
        assertThat(queue.list(JobFilter.forPr(PR))).isEmpty();
        assertThat(queue.submit(explain(PR, "r2")).created()).isTrue();
    }

    @Test
    void anExplainIsNeverResumed() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.EXPLAIN, Handlers.ai((job, params, context) -> {
            throw new JobOutcomeException(JobOutcome.budgetExceeded("BUDGET_EXCEEDED: the run stopped at its cap"));
        }));
        queue.start();
        JobId job = queue.enqueue(explain(PR, "r1")).id();
        assertThat(awaitTerminal(queue, job).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(queue.resume(job)).isFalse();
    }

    private static Job awaitTerminal(JobQueue queue, JobId id) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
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
