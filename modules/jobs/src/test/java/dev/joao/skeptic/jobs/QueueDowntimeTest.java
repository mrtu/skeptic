package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.jobs.internal.JobQueueImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Run time beside wall time, jobs ended by the Mac's down time, and their resume after a wake (JOB-2). The monotonic
 * source and the wall clock are the test's: a sleep is the wall clock moving alone.
 */
class QueueDowntimeTest {
    private static final int PR = 18;
    private static final String HEAD = "h18";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T03:00:00Z"));
    private final AtomicLong nanos = new AtomicLong(5_000_000_000L);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(18));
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

    private void awake(Duration duration) {
        clock.advance(duration);
        nanos.addAndGet(duration.toNanos());
    }

    private void asleep(Duration duration) {
        clock.advance(duration);
    }

    @Test
    void aJobRecordsItsRunTimeAndTheTimeTheMacSleptWithinIt() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            awake(Duration.ofMinutes(12));
            asleep(Duration.ofMinutes(47));
            downtime.check();
            awake(Duration.ofMinutes(3));
        }));
        queue.start();

        Job done = awaitTerminal(queue, queue.enqueue(sync("{}")).id());

        assertThat(done.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(done.runMs()).hasValue(Duration.ofMinutes(15).toMillis());
        assertThat(done.sleptMs()).hasValue(Duration.ofMinutes(47).toMillis());
        assertThat(Duration.between(
                        done.started().orElseThrow(), done.finished().orElseThrow()))
                .isEqualTo(Duration.ofMinutes(62));
    }

    @Test
    void aSleepNoCheckSawIsStillCountedWhenTheJobEnds() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            awake(Duration.ofSeconds(5));
            asleep(Duration.ofMinutes(20));
            awake(Duration.ofSeconds(5));
        }));
        queue.start();

        Job done = awaitTerminal(queue, queue.enqueue(sync("{}")).id());

        assertThat(done.runMs()).hasValue(10_000L);
        assertThat(done.sleptMs()).hasValue(Duration.ofMinutes(20).toMillis());
    }

    @Test
    void aJobWithoutASleepHasNoSleptTime() {
        JobQueue queue = newQueue();
        queue.registerHandler(
                JobType.SYNC, Handlers.deterministic((job, params, context) -> awake(Duration.ofSeconds(90))));
        queue.start();

        Job done = awaitTerminal(queue, queue.enqueue(sync("{}")).id());

        assertThat(done.runMs()).hasValue(90_000L);
        assertThat(done.sleptMs()).hasValue(0L);
    }

    @Test
    void aRunningJobShowsItsRunTimeAndSleepSoFar() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            started.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
        }));
        queue.start();
        Job job = queue.enqueue(sync("{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(queue.findById(job.id()).orElseThrow().sleptMs()).hasValue(0L);

        awake(Duration.ofMinutes(2));
        asleep(Duration.ofMinutes(30));
        awake(Duration.ofMinutes(1));
        Job running = queue.findById(job.id()).orElseThrow();

        assertThat(running.status()).isEqualTo(JobStatus.RUNNING);
        assertThat(running.runMs()).hasValue(Duration.ofMinutes(3).toMillis());
        assertThat(running.sleptMs()).hasValue(Duration.ofMinutes(30).toMillis());
        assertThat(queue.latest(JobFilter.all(), 5).getFirst().runMs())
                .hasValue(Duration.ofMinutes(3).toMillis());
        release.countDown();
        assertThat(awaitTerminal(queue, job.id()).runMs())
                .hasValue(Duration.ofMinutes(3).toMillis());
    }

    @Test
    void aJobNeverStartedHasNoRunTime() {
        JobQueue queue = newQueue();
        Job queued = queue.enqueue(sync("{}"));
        assertThat(queue.findById(queued.id()).orElseThrow().runMs()).isEmpty();
        assertThat(queue.findById(queued.id()).orElseThrow().sleptMs()).isEmpty();
    }

    @Test
    void aJobCancelledWhileItRunsKeepsItsRunTime() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            awake(Duration.ofSeconds(40));
            started.countDown();
            Handlers.awaitCancel(context);
        }));
        queue.start();
        Job job = queue.enqueue(sync("{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        queue.cancel(job.id());

        Job cancelled = awaitRunTime(queue, job.id());
        assertThat(cancelled.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(cancelled.runMs()).hasValue(40_000L);
    }

    @Test
    void anAiJobStoppedByASleepEndsInterruptedWithItsReasonAndResumesAddingItsRunTime() {
        JobQueue queue = newQueue();
        AtomicInteger attempts = new AtomicInteger();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            awake(Duration.ofMinutes(attempts.incrementAndGet() == 1 ? 10 : 5));
            if (attempts.get() == 1) {
                throw new JobOutcomeException(JobOutcome.interrupted(
                        JobOutcome.PAUSED_BY_SLEEP + ": the call stalled across a sleep of 47 min"));
            }
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.POLLER));

        Job interrupted = awaitTerminal(queue, job.id());
        assertThat(interrupted.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(interrupted.error()).hasValue("PAUSED_BY_SLEEP: the call stalled across a sleep of 47 min");
        assertThat(interrupted.runMs()).hasValue(Duration.ofMinutes(10).toMillis());

        assertThat(queue.resume(job.id())).isTrue();
        Job resumed = awaitTerminal(queue, job.id());
        assertThat(resumed.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(resumed.runMs()).hasValue(Duration.ofMinutes(15).toMillis());
    }

    /**
     * FIX-32: the ending commits the run time with the status while the handler's context is still registered as
     * running. A read in that window, here a listener of the committed ending, which runs on the worker before it
     * returns, must not add the attempt's live run time a second time. Before the fix every such read did, and the
     * test's poll caught one now and then: {@code runMs} 1200000 for 900000.
     */
    @Test
    void aJobReadJustAsItsEndingCommitsCountsItsRunTimeOnce() {
        JobQueue queue = newQueue();
        AtomicInteger attempts = new AtomicInteger();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            awake(Duration.ofMinutes(attempts.incrementAndGet() == 1 ? 10 : 5));
            if (attempts.get() == 1) {
                throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
            }
        }));
        List<Job> seenAtEnding = new CopyOnWriteArrayList<>();
        events.subscribe(event -> {
            if (event.type().equals("interrupted") || event.type().equals("succeeded")) {
                seenAtEnding.add(queue.findById(event.job()).orElseThrow());
            }
        });
        queue.start();
        Job job = queue.enqueue(review(JobPriority.POLLER));
        awaitTerminal(queue, job.id());
        assertThat(queue.resume(job.id())).isTrue();
        awaitStatus(queue, job.id(), JobStatus.SUCCEEDED);

        assertThat(seenAtEnding)
                .extracting(Job::status, j -> j.runMs().orElseThrow())
                .containsExactly(
                        tuple(JobStatus.INTERRUPTED, Duration.ofMinutes(10).toMillis()),
                        tuple(JobStatus.SUCCEEDED, Duration.ofMinutes(15).toMillis()));
    }

    @Test
    void aNetworkLossAJobMetIsRecordedAsASystemEvent() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            throw new JobOutcomeException(
                    JobOutcome.interrupted(JobOutcome.NETWORK_LOST + ": API Error: Connection error."));
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.POLLER));

        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);

        assertThat(downtime.recent(5)).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo(Downtime.NETWORK_LOST);
            assertThat(e.detail())
                    .isEqualTo("job " + job.id().value() + ": NETWORK_LOST: API Error: Connection error.");
        });
        assertThat(downtime.networkDown()).isTrue();
    }

    @Test
    void aSleepInterruptionIsNoNetworkLoss() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
        }));
        queue.start();
        assertThat(awaitTerminal(
                                queue, queue.enqueue(review(JobPriority.POLLER)).id())
                        .status())
                .isEqualTo(JobStatus.INTERRUPTED);
        assertThat(downtime.recent(5)).isEmpty();
        assertThat(downtime.networkDown()).isFalse();
    }

    @Test
    void aJobTheUserStartedInThisSessionResumesByItselfOnceTheMacIsAvailable() {
        JobQueueImpl queue = newQueue();
        AtomicInteger attempts = new AtomicInteger();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            if (attempts.incrementAndGet() == 1) {
                // The call failed across a sleep: the runner saw the wake a few seconds ago
                asleep(Duration.ofMinutes(47));
                downtime.check();
                awake(Duration.ofSeconds(5));
                throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
            }
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.USER));
        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);

        // Awake for seconds only, maybe a DarkWake: it waits
        assertThat(queue.resumeAfterWake()).isZero();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);

        awake(Downtime.MIN_AWAKE);
        // The idle AI worker may resume it first: either way it resumes once
        queue.resumeAfterWake();

        Job resumed = awaitStatus(queue, job.id(), JobStatus.SUCCEEDED);
        assertThat(resumed.attempt()).isEqualTo(2);
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(queue.resumeAfterWake()).isZero();
    }

    @Test
    void theAiWorkerResumesItWhenIdleWithoutBeingAsked() {
        JobQueue queue = newQueue();
        AtomicInteger attempts = new AtomicInteger();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
            }
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.USER));

        // Awake since the start: the worker's next idle poll resumes it
        assertThat(awaitStatus(queue, job.id(), JobStatus.SUCCEEDED).attempt()).isEqualTo(2);
    }

    @Test
    void aNetworkLossResumesOnlyOnceTheNetworkCountsAsBack() {
        JobQueueImpl queue = newQueue();
        AtomicInteger attempts = new AtomicInteger();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            if (attempts.incrementAndGet() == 1) {
                throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.NETWORK_LOST + ": ENOTFOUND"));
            }
        }));
        Job job = queue.enqueue(review(JobPriority.USER));
        queue.start();
        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);

        assertThat(queue.resumeAfterWake()).isZero();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        awake(Downtime.NETWORK_RETRY);
        queue.resumeAfterWake();
        assertThat(awaitStatus(queue, job.id(), JobStatus.SUCCEEDED).attempt()).isEqualTo(2);
    }

    @Test
    void aJobNotStartedByTheUserWaitsForAClick() {
        JobQueueImpl queue = newQueue();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.POLLER));
        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);

        awake(Duration.ofMinutes(10));
        assertThat(queue.resumeAfterWake()).isZero();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    @Test
    void aJobInterruptedInAnEarlierSessionWaitsForAClick() {
        JobQueueImpl first = newQueue();
        first.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            // Just woken: the first session never finds the Mac available
            asleep(Duration.ofMinutes(30));
            downtime.check();
            throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
        }));
        first.start();
        Job job = first.enqueue(review(JobPriority.USER));
        assertThat(awaitTerminal(first, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);
        first.close();

        JobQueueImpl second = newQueue();
        second.registerHandler(JobType.REVIEW, Handlers.ai((id, params, context) -> {}));
        second.start();
        awake(Duration.ofMinutes(10));

        assertThat(second.resumeAfterWake()).isZero();
        assertThat(second.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    @Test
    void anInterruptionForAnotherReasonIsNotResumedByItself() {
        JobQueueImpl queue = newQueue();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            throw new JobOutcomeException(JobOutcome.interrupted("INTERRUPTED: stopped"));
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.USER));
        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);

        awake(Duration.ofMinutes(10));
        assertThat(queue.resumeAfterWake()).isZero();
    }

    @Test
    void aJobResumesByItselfAtMostThreeTimesThenWaitsForAClick() {
        JobQueueImpl queue = newQueue();
        AtomicInteger attempts = new AtomicInteger();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            attempts.incrementAndGet();
            throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
        }));
        Job job = queue.enqueue(review(JobPriority.USER));
        queue.start();
        for (int i = 0; i < JobQueueImpl.MAX_AUTO_RESUMES; i++) {
            awaitAttempts(attempts, i + 1);
            awaitTerminal(queue, job.id());
            queue.resumeAfterWake();
        }
        awaitAttempts(attempts, JobQueueImpl.MAX_AUTO_RESUMES + 1);
        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);

        assertThat(queue.resumeAfterWake()).isZero();
        // Longer than the idle worker's poll: it does not resume it either
        LockSupport.parkNanos(Duration.ofMillis(1500).toNanos());
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(attempts.get()).isEqualTo(JobQueueImpl.MAX_AUTO_RESUMES + 1);
        // The user's click still resumes it
        assertThat(queue.resume(job.id())).isTrue();
    }

    @Test
    void aJobTheUserDismissedIsNotResumed() {
        JobQueueImpl queue = newQueue();
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            asleep(Duration.ofMinutes(10));
            downtime.check();
            throw new JobOutcomeException(JobOutcome.interrupted(JobOutcome.PAUSED_BY_SLEEP + ": slept"));
        }));
        queue.start();
        Job job = queue.enqueue(review(JobPriority.USER));
        assertThat(awaitTerminal(queue, job.id()).status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(queue.dismiss(job.id(), "not now")).isTrue();

        awake(Duration.ofMinutes(10));
        assertThat(queue.resumeAfterWake()).isZero();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    private static EnqueueRequest sync(String params) {
        return new EnqueueRequest(JobType.SYNC, OptionalInt.of(PR), HEAD, params, JobPriority.USER);
    }

    private static EnqueueRequest review(JobPriority priority) {
        return new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR), HEAD, "{}", priority);
    }

    private static void awaitAttempts(AtomicInteger attempts, int count) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (attempts.get() < count) {
            assertThat(System.nanoTime()).as("attempt %s", count).isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }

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

    private static Job awaitStatus(JobQueue queue, JobId id, JobStatus status) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (true) {
            Job job = queue.findById(id).orElseThrow();
            if (job.status() == status) {
                return job;
            }
            assertThat(System.nanoTime())
                    .as("job %s still %s", id, job.status())
                    .isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }

    /** A job cancelled while it runs has its run time written once its handler returns. */
    private static Job awaitRunTime(JobQueue queue, JobId id) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (true) {
            Job job = queue.findById(id).orElseThrow();
            if (job.status().isTerminal() && job.runMs().isPresent()) {
                return job;
            }
            assertThat(System.nanoTime()).as("job %s run time", id).isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }
}
