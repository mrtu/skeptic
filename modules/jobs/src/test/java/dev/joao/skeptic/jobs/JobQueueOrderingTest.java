package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Status changes that race (Fable review of wave 2b, C1 to C4 and the notes after them). Each race is forced into
 * its bad order with a hook on the database or with latches, never left to timing.
 */
class JobQueueOrderingTest {
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final HookedDataSource hooked = new HookedDataSource(db.dataSource());
    private final MutableClock clock = new MutableClock();
    private final JobEventsImpl events = new JobEventsImpl(hooked, clock);
    private final CostLedgerImpl ledger = new CostLedgerImpl(hooked);
    private final JobQueueImpl queue =
            new JobQueueImpl(hooked, clock, new UlidGenerator(clock, new Random(5)), events, ledger);

    @AfterEach
    void tearDown() {
        queue.close();
        db.close();
    }

    @Test
    void cancelDoesNotOverwriteAJobThatEndedBetweenItsReadAndItsWrite() {
        Job job = queue.enqueue(sync(1, "{}"));
        setStatus(job.id(), JobStatus.RUNNING);
        // The worker finishes the job just before cancel writes
        hooked.once(sql -> sql.startsWith("UPDATE job SET status"), connection -> {
            try (var statement = connection.prepareStatement("UPDATE job SET status = 'SUCCEEDED' WHERE id = ?")) {
                statement.setString(1, job.id().value());
                statement.executeUpdate();
            }
        });

        assertThat(queue.cancel(job.id())).isFalse();

        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(types(job.id())).doesNotContain("cancelled");
    }

    @Test
    void cancelOfAFinishedJobIsRefused() {
        Job job = queue.enqueue(sync(1, "{}"));
        setStatus(job.id(), JobStatus.NEEDS_ATTENTION);

        assertThat(queue.cancel(job.id())).isFalse();
        assertThat(queue.cancel(JobId.of(new UlidGenerator(clock, new Random(99)).next())))
                .isFalse();
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
    }

    @Test
    void aTerminalStatusIsNeverStoredWithoutTheEventThatRecordsIt() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch secondRan = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            if (params.contains("second")) {
                secondRan.countDown();
                return;
            }
            started.countDown();
            go.await();
        }));
        queue.start();
        Job first = queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(1), "h", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(2), "h", "{\"second\":1}", JobPriority.USER));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        // The next event is the first review's terminal one, and it can't be stored
        hooked.once(sql -> sql.startsWith("INSERT INTO job_event"), connection -> {
            throw new SQLException("disk full");
        });

        go.countDown();

        // One AI worker: the second review runs only once the first one's ending has been attempted
        assertThat(secondRan.await(5, TimeUnit.SECONDS)).isTrue();
        Job after = queue.findById(first.id()).orElseThrow();
        // The success and its event rolled back together. The job then ends FAILED, with that event
        assertThat(types(first.id())).doesNotContain("succeeded");
        assertThat(after.status()).isEqualTo(JobStatus.FAILED);
        assertThat(types(first.id())).endsWith("failed");
    }

    @Test
    void closeCancelsRunningHandlersAndWaitsForThemToReturn() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch sawCancel = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean returned = new AtomicBoolean();
        AtomicBoolean closeReturned = new AtomicBoolean();
        AtomicBoolean closeHadReturnedAtRelease = new AtomicBoolean(true);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            sawCancel.countDown();
            release.await();
            returned.set(true);
        }));
        queue.start();
        Job job = queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(7), "h", "{}", JobPriority.USER));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> releaser = CompletableFuture.runAsync(() -> {
            try {
                sawCancel.await();
                closeHadReturnedAtRelease.set(closeReturned.get());
                release.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        queue.close();
        closeReturned.set(true);

        releaser.get(5, TimeUnit.SECONDS);
        assertThat(closeHadReturnedAtRelease).isFalse();
        assertThat(returned).isTrue();
        // A handler that returns once cancelled by a shutdown doesn't make its job SUCCEEDED
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(types(job.id())).contains("interrupted").doesNotContain("succeeded");
    }

    @Test
    void closeInterruptsHandlersThatIgnoreTheCancelAfterTheGrace() throws Exception {
        JobQueueImpl impatient =
                new JobQueueImpl(hooked, clock, new UlidGenerator(clock, new Random(6)), events, ledger, Duration.ZERO);
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        impatient.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            }
        }));
        impatient.start();
        Job job = impatient.enqueue(sync(3, "{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        impatient.close();

        assertThat(interrupted).isTrue();
        assertThat(impatient.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    @Test
    void aReviewWithNoBudgetLeftReleasesThePrLock() throws Exception {
        ledger.setCapFor(5, BigDecimal.ONE);
        Job spent = queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(5), "h", "{}", JobPriority.USER));
        insertLedger(5, "h", spent.id(), "1.00");
        CountDownLatch exported = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            throw new AssertionError("no budget, must not run");
        }));
        queue.registerHandler(JobType.EXPORT, Handlers.deterministic((job, params, context) -> exported.countDown()));
        queue.start();
        awaitStatus(spent.id(), JobStatus.BUDGET_EXCEEDED);

        queue.enqueue(new EnqueueRequest(JobType.EXPORT, OptionalInt.of(5), "h", "{}", JobPriority.USER));

        assertThat(exported.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void workersSkipAJobWhosePrLockIsHeldAndRunTheNextOne() throws Exception {
        CountDownLatch reviewStarted = new CountDownLatch(1);
        CountDownLatch reviewMayEnd = new CountDownLatch(1);
        CountDownLatch synced = new CountDownLatch(1);
        CountDownLatch exported = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, Handlers.ai((job, params, context) -> {
            reviewStarted.countDown();
            reviewMayEnd.await();
        }));
        queue.registerHandler(JobType.EXPORT, Handlers.deterministic((job, params, context) -> exported.countDown()));
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> synced.countDown()));
        queue.start();
        queue.enqueue(new EnqueueRequest(JobType.REVIEW, OptionalInt.of(5), "h", "{}", JobPriority.USER));
        assertThat(reviewStarted.await(5, TimeUnit.SECONDS)).isTrue();

        // The export of PR 5 is first in line but waits for the review's lock. The sync of PR 6 must not wait
        Job export = queue.enqueue(new EnqueueRequest(JobType.EXPORT, OptionalInt.of(5), "h", "{}", JobPriority.USER));
        clock.advance(Duration.ofSeconds(1));
        queue.enqueue(sync(6, "{}"));

        assertThat(synced.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(exported.getCount()).isEqualTo(1);
        assertThat(queue.findById(export.id()).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        reviewMayEnd.countDown();
        assertThat(exported.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void aCancelledJobWhoseHandlerStillRunsDeduplicates() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch sawCancel = new CountDownLatch(1);
        CountDownLatch mayReturn = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            if (started.getCount() == 0) {
                return;
            }
            started.countDown();
            Handlers.awaitCancel(context);
            sawCancel.countDown();
            mayReturn.await();
            returned.countDown();
        }));
        queue.start();
        Job first = queue.enqueue(sync(1, "{}"));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(queue.cancel(first.id())).isTrue();
        assertThat(sawCancel.await(5, TimeUnit.SECONDS)).isTrue();

        Enqueued again = queue.submit(sync(1, "{}"));

        assertThat(again.created()).isFalse();
        assertThat(again.job().id()).isEqualTo(first.id());
        assertThat(again.job().status()).isEqualTo(JobStatus.CANCELLED);

        mayReturn.countDown();
        assertThat(returned.await(5, TimeUnit.SECONDS)).isTrue();
        Enqueued afterReturn = queue.submit(sync(1, "{}"));
        while (!afterReturn.created()) {
            // The worker removes the context just after the handler returns
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
            afterReturn = queue.submit(sync(1, "{}"));
        }
        assertThat(afterReturn.job().id()).isNotEqualTo(first.id());
    }

    @ParameterizedTest
    @EnumSource(
            value = JobStatus.class,
            names = {"NEEDS_ATTENTION", "INTERRUPTED", "BUDGET_EXCEEDED", "SUCCEEDED", "FAILED", "ABORTED"})
    void aJobThatEndedDoesNotBlockANewIdenticalOne(JobStatus ended) {
        Job old = queue.enqueue(sync(1, "{}"));
        setStatus(old.id(), ended);

        Enqueued next = queue.submit(sync(1, "{}"));

        assertThat(next.created()).isTrue();
        assertThat(next.job().id()).isNotEqualTo(old.id());
    }

    @ParameterizedTest
    @EnumSource(
            value = JobStatus.class,
            names = {"QUEUED", "RUNNING"})
    void aLiveJobDeduplicatesAndSubmitSaysSo(JobStatus live) {
        Enqueued first = queue.submit(sync(1, "{}"));
        assertThat(first.created()).isTrue();
        setStatus(first.job().id(), live);

        Enqueued second = queue.submit(sync(1, "{}"));

        assertThat(second.created()).isFalse();
        assertThat(second.job().id()).isEqualTo(first.job().id());
        assertThat(queue.enqueue(sync(1, "{}")).id()).isEqualTo(first.job().id());
    }

    @Test
    void latestListsTheNewestJobsFirstUpToTheLimit() {
        Job a = queue.enqueue(sync(1, "{\"n\":1}"));
        clock.advance(Duration.ofSeconds(1));
        Job b = queue.enqueue(sync(1, "{\"n\":2}"));
        clock.advance(Duration.ofSeconds(1));
        Job c = queue.enqueue(sync(2, "{\"n\":3}"));

        assertThat(queue.latest(JobFilter.all(), 2)).extracting(Job::id).containsExactly(c.id(), b.id());
        assertThat(queue.latest(JobFilter.forPr(1), 5)).extracting(Job::id).containsExactly(b.id(), a.id());
        assertThat(queue.latest(JobFilter.all(), 0)).isEmpty();
        assertThat(events.latest(a.id(), 5)).extracting(JobEvent::type).containsExactly("queued");
    }

    private static EnqueueRequest sync(int pr, String params) {
        return new EnqueueRequest(JobType.SYNC, OptionalInt.of(pr), "h", params, JobPriority.USER);
    }

    private void setStatus(JobId id, JobStatus status) {
        db.jdbc()
                .sql("UPDATE job SET status = ? WHERE id = ?")
                .param(status.name())
                .param(id.value())
                .update();
    }

    private void insertLedger(int pr, String head, JobId job, String cost) {
        db.jdbc()
                .sql("""
                        INSERT INTO cost_ledger (pr_number, head_sha, job_id, job_type, cost_usd, recorded_at)
                        VALUES (?, ?, ?, 'REVIEW', ?, ?)
                        """)
                .param(pr)
                .param(head)
                .param(job.value())
                .param(new BigDecimal(cost))
                .param(clock.instant().toString())
                .update();
    }

    private List<String> types(JobId job) {
        return events.after(job, 0).stream().map(JobEvent::type).toList();
    }

    private void awaitStatus(JobId id, JobStatus expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (queue.findById(id).orElseThrow().status() != expected) {
            assertThat(System.nanoTime())
                    .as("job %s never reached %s", id, expected)
                    .isLessThan(deadline);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }
}
