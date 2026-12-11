package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.jobs.internal.JobQueueImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The second AI lane (THR-4, finding-threads §2.1): one worker that claims only {@code ASK}, so a reply runs beside a
 * review and two replies never run at once, the limits of one ask per finding and three per PR, and an ask that is
 * never resumed and never refused for a budget under 1 USD (its handler decides).
 */
class AskLaneTest {
    private static final int PR = 31;
    private static final String HEAD = "h31";
    private static final String F1 = "01JF5Q7A0000000000000F1ND1";
    private static final String F2 = "01JF5Q7A0000000000000F1ND2";
    private static final String F3 = "01JF5Q7A0000000000000F1ND3";
    private static final String F4 = "01JF5Q7A0000000000000F1ND4";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T10:00:00Z"));
    private final AtomicLong nanos = new AtomicLong(5_000_000_000L);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(31));
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final Downtime downtime = JobsModule.downtime(db.dataSource(), clock, nanos::get);
    private final List<JobQueue> queues = new ArrayList<>();

    @AfterEach
    void tearDown() {
        queues.forEach(JobQueue::close);
        db.close();
    }

    private JobQueueImpl newQueue() {
        JobQueueImpl queue = (JobQueueImpl)
                JobsModule.queue(db.dataSource(), clock, ids, events, JobsModule.costLedger(db.dataSource()), downtime);
        queues.add(queue);
        return queue;
    }

    private static String params(String finding, String message) {
        return "{\"target\":\"FINDING\",\"finding\":\"" + finding + "\",\"message\":\"" + message + "\"}";
    }

    private static EnqueueRequest ask(String finding, String message) {
        return new EnqueueRequest(JobType.ASK, OptionalInt.of(PR), HEAD, params(finding, message), JobPriority.USER);
    }

    private static EnqueueRequest ask(int pr, String finding, String message) {
        return new EnqueueRequest(JobType.ASK, OptionalInt.of(pr), HEAD, params(finding, message), JobPriority.USER);
    }

    private static EnqueueRequest review() {
        return new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR), HEAD, "{}", JobPriority.USER);
    }

    @Test
    void anAskStartsAndFinishesWhileAReviewRuns() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch reviewStarted = new CountDownLatch(1);
        CountDownLatch releaseReview = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            reviewStarted.countDown();
            assertThat(releaseReview.await(10, TimeUnit.SECONDS)).isTrue();
        }));
        queue.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {}));
        queue.start();

        JobId reviewJob = queue.enqueue(review()).id();
        assertThat(reviewStarted.await(5, TimeUnit.SECONDS)).isTrue();
        JobId askJob = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();

        assertThat(awaitTerminal(queue, askJob).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(queue.findById(reviewJob).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
        releaseReview.countDown();
        assertThat(awaitTerminal(queue, reviewJob).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void aReviewIsNotHeldUpByARunningAsk() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch askStarted = new CountDownLatch(1);
        CountDownLatch releaseAsk = new CountDownLatch(1);
        queue.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {
            askStarted.countDown();
            assertThat(releaseAsk.await(10, TimeUnit.SECONDS)).isTrue();
        }));
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {}));
        queue.start();

        JobId askJob = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();
        assertThat(askStarted.await(5, TimeUnit.SECONDS)).isTrue();
        JobId reviewJob = queue.enqueue(review()).id();

        assertThat(awaitTerminal(queue, reviewJob).status()).isEqualTo(JobStatus.SUCCEEDED);
        releaseAsk.countDown();
        assertThat(awaitTerminal(queue, askJob).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void twoAsksNeverRunAtOnceTheSecondWaits() throws Exception {
        JobQueue queue = newQueue();
        AtomicInteger running = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        queue.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {
            most.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                if (params.contains(F1)) {
                    firstStarted.countDown();
                    assertThat(releaseFirst.await(10, TimeUnit.SECONDS)).isTrue();
                }
            } finally {
                running.decrementAndGet();
            }
        }));
        queue.start();

        JobId first = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();
        assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
        JobId second = queue.enqueue(ask(F2, "01JF5Q7A0000000000000MSG02")).id();
        LockSupport.parkNanos(Duration.ofMillis(300).toNanos());

        assertThat(queue.findById(second).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        releaseFirst.countDown();
        assertThat(awaitTerminal(queue, first).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(awaitTerminal(queue, second).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(most.get()).isEqualTo(1);
    }

    @Test
    void aSecondAskOnOneFindingIsRefusedWhileTheFirstIsQueued() {
        JobQueue queue = newQueue();
        queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01"));

        assertThatThrownBy(() -> queue.submit(ask(F1, "01JF5Q7A0000000000000MSG02")))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.ASK_RUNNING));
        assertThat(queue.list(JobFilter.all())).hasSize(1);
    }

    @Test
    void theSameAskAgainIsTheSameJobNotARefusal() {
        JobQueue queue = newQueue();
        Enqueued first = queue.submit(ask(F1, "01JF5Q7A0000000000000MSG01"));

        Enqueued again = queue.submit(ask(F1, "01JF5Q7A0000000000000MSG01"));

        assertThat(again.created()).isFalse();
        assertThat(again.job().id()).isEqualTo(first.job().id());
    }

    @Test
    void aFourthAskOnOnePrIsRefusedAndOneOnAnotherPrIsNot() {
        JobQueue queue = newQueue();
        queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01"));
        queue.enqueue(ask(F2, "01JF5Q7A0000000000000MSG02"));
        queue.enqueue(ask(F3, "01JF5Q7A0000000000000MSG03"));

        assertThatThrownBy(() -> queue.submit(ask(F4, "01JF5Q7A0000000000000MSG04")))
                .isInstanceOfSatisfying(
                        JobRefusedException.class, e -> assertThat(e.code()).isEqualTo(JobQueue.ASK_QUEUE_FULL));
        assertThat(queue.submit(ask(32, F4, "01JF5Q7A0000000000000MSG04")).created())
                .isTrue();
    }

    @Test
    void anEndedAskNoLongerCountsAgainstTheLimits() {
        JobQueue queue = newQueue();
        JobId first = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();
        queue.enqueue(ask(F2, "01JF5Q7A0000000000000MSG02"));
        queue.enqueue(ask(F3, "01JF5Q7A0000000000000MSG03"));
        assertThat(queue.cancel(first)).isTrue();

        assertThat(queue.submit(ask(F1, "01JF5Q7A0000000000000MSG05")).created())
                .isTrue();
    }

    @Test
    void anAskRunsOnWhatRemainsUnderTheCapEvenBelowOneDollar() throws Exception {
        JobQueue queue = newQueue();
        queue.registerHandler(
                JobType.REVIEW,
                Handlers.ai((job, params, context) ->
                        context.recordCost(new BigDecimal("29.60"), 0, 0, 1, Duration.ofSeconds(1))));
        ConcurrentHashMap<String, BigDecimal> budgets = new ConcurrentHashMap<>();
        queue.registerHandler(
                JobType.ASK,
                Handlers.ai((job, params, context) ->
                        budgets.put(job.value(), context.remainingBudget().orElseThrow())));
        queue.start();
        awaitTerminal(queue, queue.enqueue(review()).id());

        JobId askJob = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();

        assertThat(awaitTerminal(queue, askJob).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(budgets.get(askJob.value())).isEqualByComparingTo("0.40");
    }

    @Test
    void anAskWithNothingLeftUnderTheCapStillReachesItsHandler() throws Exception {
        JobQueue queue = newQueue();
        queue.registerHandler(
                JobType.REVIEW,
                Handlers.ai((job, params, context) ->
                        context.recordCost(new BigDecimal("30.00"), 0, 0, 1, Duration.ofSeconds(1))));
        ConcurrentHashMap<String, BigDecimal> budgets = new ConcurrentHashMap<>();
        queue.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {
            budgets.put(job.value(), context.remainingBudget().orElseThrow());
            throw new JobOutcomeException(JobOutcome.budgetExceeded("NO_BUDGET: nothing remains"));
        }));
        queue.start();
        awaitTerminal(queue, queue.enqueue(review()).id());

        JobId askJob = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();

        Job done = awaitTerminal(queue, askJob);
        assertThat(done.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(done.error()).contains("NO_BUDGET: nothing remains");
        assertThat(budgets.get(askJob.value())).isEqualByComparingTo("0");
    }

    @Test
    void anAskIsNeverResumedWhetherOverBudgetOrInterrupted() throws Exception {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {
            if (params.contains(F1)) {
                throw new JobOutcomeException(JobOutcome.budgetExceeded("BUDGET_EXCEEDED: the reply hit its budget"));
            }
            throw new JobOutcomeException(JobOutcome.interrupted("PAUSED_BY_SLEEP: the Mac slept"));
        }));
        queue.start();

        JobId overBudget = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();
        JobId slept = queue.enqueue(ask(F2, "01JF5Q7A0000000000000MSG02")).id();
        assertThat(awaitTerminal(queue, overBudget).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(awaitTerminal(queue, slept).status()).isEqualTo(JobStatus.INTERRUPTED);

        assertThat(queue.resume(overBudget)).isFalse();
        assertThat(queue.resume(slept)).isFalse();
        // Nor by itself once the Mac is available: the user asks again, a fresh session
        nanos.addAndGet(Duration.ofMinutes(5).toNanos());
        clock.advance(Duration.ofMinutes(5));
        assertThat(((JobQueueImpl) queue).resumeAfterWake()).isZero();
        assertThat(queue.findById(slept).orElseThrow().attempt()).isEqualTo(1);
    }

    @Test
    void aShutdownLeavesARunningAskInterruptedAndNotResumable() throws Exception {
        JobQueueImpl queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        queue.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            assertThat(context.isShuttingDown()).isTrue();
        }));
        queue.start();
        JobId askJob = queue.enqueue(ask(F1, "01JF5Q7A0000000000000MSG01")).id();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        queue.close();

        assertThat(queue.findById(askJob).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        JobQueue next = newQueue();
        next.registerHandler(JobType.ASK, Handlers.ai((job, params, context) -> {}));
        next.start();
        assertThat(next.resume(askJob)).isFalse();
        assertThat(next.findById(askJob).map(Job::status)).isEqualTo(Optional.of(JobStatus.INTERRUPTED));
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
