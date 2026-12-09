package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A stopped review the user dismisses can no longer be resumed (wave M2c review, F13-5), and an ended job's status
 * can be settled by what happened after it ended (wave 4 review, F9-3). Both are recorded as an event.
 */
class DismissJobTest {
    private static final int PR = 7;
    private static final String HEAD = "h7";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(13));
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final List<JobQueue> queues = new ArrayList<>();
    private final List<JobId> abandoned = new CopyOnWriteArrayList<>();

    @AfterEach
    void tearDown() {
        queues.forEach(JobQueue::close);
        db.close();
    }

    private JobQueue newQueue(Handlers.Body body) {
        JobQueue queue = JobsModule.queue(db.dataSource(), clock, ids, events, JobsModule.costLedger(db.dataSource()));
        queues.add(queue);
        JobHandler run = Handlers.ai(body);
        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                run.handle(job, params, context);
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }

            @Override
            public void abandoned(JobId job) {
                abandoned.add(job);
            }
        });
        return queue;
    }

    private JobQueue newQueue() {
        return newQueue((job, params, context) -> {});
    }

    private JobId insert(JobStatus status) {
        JobId id = JobId.of(ids.next());
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at, error)
                        VALUES (?, 'REVIEW', ?, ?, '{}', ?, ?, 1, ?, 'stopped')
                        """)
                .param(id.value())
                .param(PR)
                .param(HEAD)
                .param(id.value())
                .param(status.name())
                .param(clock.instant().toString())
                .update();
        return id;
    }

    private List<String> eventTypes(JobId id) {
        return events.after(id, 0).stream().map(JobEvent::type).toList();
    }

    @Test
    void aBudgetExceededReviewIsDismissedAndCanNoLongerBeResumed() {
        JobQueue queue = newQueue();
        JobId job = insert(JobStatus.BUDGET_EXCEEDED);

        assertThat(queue.dismiss(job, "the user started over")).isTrue();

        Job row = queue.findById(job).orElseThrow();
        assertThat(row.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(row.error())
                .hasValueSatisfying(
                        e -> assertThat(e).startsWith(JobQueue.DISMISSED + ": ").contains("the user started over"));
        assertThat(eventTypes(job)).containsExactly("dismissed");
        assertThat(events.after(job, 0).getFirst().summary()).contains("the user started over");
        assertThat(queue.resume(job)).isFalse();
        // The handler cleans up what the stopped attempt left, as for a job cancelled while queued
        assertThat(abandoned).containsExactly(job);
    }

    @Test
    void anInterruptedReviewIsDismissed() {
        JobQueue queue = newQueue();
        JobId job = insert(JobStatus.INTERRUPTED);

        assertThat(queue.dismiss(job, "no longer needed")).isTrue();

        assertThat(queue.findById(job).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(abandoned).containsExactly(job);
    }

    @Test
    void onlyAStoppedJobIsDismissed() {
        JobQueue queue = newQueue();
        for (JobStatus status : List.of(
                JobStatus.QUEUED,
                JobStatus.SUCCEEDED,
                JobStatus.FAILED,
                JobStatus.NEEDS_ATTENTION,
                JobStatus.CANCELLED,
                JobStatus.ABORTED)) {
            JobId job = insert(status);

            assertThat(queue.dismiss(job, "x")).as(status.name()).isFalse();

            assertThat(queue.findById(job).orElseThrow().status()).isEqualTo(status);
            assertThat(eventTypes(job)).isEmpty();
        }
        assertThat(queue.dismiss(JobId.of(ids.next()), "x")).isFalse();
        assertThat(abandoned).isEmpty();
    }

    @Test
    void aResumedReviewThatRunsAgainIsNotDismissed() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        JobQueue queue = newQueue((job, params, context) -> {
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
        });
        queue.start();
        JobId job = insert(JobStatus.BUDGET_EXCEEDED);
        assertThat(queue.resume(job)).isTrue();
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(queue.dismiss(job, "x")).isFalse();

        release.countDown();
        assertThat(abandoned).isEmpty();
    }

    @Test
    void anEndedJobsStatusIsSettledWithAnEvent() {
        JobQueue queue = newQueue();
        JobId job = insert(JobStatus.NEEDS_ATTENTION);

        assertThat(queue.settle(job, JobStatus.SUCCEEDED, "MERGED_AT_START: merged at the next start"))
                .isTrue();

        Job row = queue.findById(job).orElseThrow();
        assertThat(row.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(row.error()).contains("MERGED_AT_START: merged at the next start");
        assertThat(eventTypes(job)).containsExactly("settled");
        assertThat(events.after(job, 0).getFirst().summary())
                .contains("needs-attention", "succeeded", "MERGED_AT_START");
        assertThat(abandoned).isEmpty();
    }

    @Test
    void theRowACrashLeftRunningIsSettledBeforeTheQueueStartsAndNotInterruptedByIt() {
        // Wave M3 review, F16-2: the start-up settles before start(), when the crashed job is still RUNNING
        JobQueue queue = newQueue();
        JobId job = insert(JobStatus.RUNNING);

        assertThat(queue.settle(job, JobStatus.SUCCEEDED, "MERGED_AT_START: merged at the next start"))
                .isTrue();
        queue.start();

        Job row = queue.findById(job).orElseThrow();
        assertThat(row.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(row.error()).contains("MERGED_AT_START: merged at the next start");
        assertThat(row.finished()).contains(clock.instant());
        assertThat(eventTypes(job)).containsExactly("settled");
        assertThat(events.after(job, 0).getFirst().summary()).contains("running", "succeeded");
        assertThat(queue.resume(job)).isFalse();
    }

    @Test
    void aRunningRowIsNotSettledOnceTheQueueRuns() {
        JobQueue queue = newQueue();
        queue.start();
        // Claimed by a worker that has not registered its context yet, as far as settle can tell
        JobId job = insert(JobStatus.RUNNING);

        assertThat(queue.settle(job, JobStatus.SUCCEEDED, "x")).isFalse();

        assertThat(queue.findById(job).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
        assertThat(eventTypes(job)).isEmpty();
    }

    @Test
    void onlyAnEndedJobIsSettledAndOnlyToAnEnding() {
        JobQueue queue = newQueue();
        JobId queued = insert(JobStatus.QUEUED);
        JobId failed = insert(JobStatus.FAILED);

        assertThat(queue.settle(queued, JobStatus.SUCCEEDED, "x")).isFalse();
        assertThat(queue.settle(failed, JobStatus.QUEUED, "x")).isFalse();
        assertThat(queue.settle(failed, JobStatus.RUNNING, "x")).isFalse();
        assertThat(queue.settle(JobId.of(ids.next()), JobStatus.SUCCEEDED, "x")).isFalse();

        assertThat(queue.findById(queued).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);
        assertThat(queue.findById(failed).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
        assertThat(eventTypes(queued)).isEmpty();
        assertThat(eventTypes(failed)).isEmpty();
    }
}
