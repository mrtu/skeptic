package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A job cancelled while queued ends for good without its handler running, so the handler hears of it and can
 * clean up what an earlier attempt left, such as a review's live drafts (Fable M2a F11-1).
 */
class AbandonedJobTest {
    private static final int PR = 7;
    private static final String HEAD = "h7";

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(11));
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final List<JobQueue> queues = new ArrayList<>();
    private final List<JobId> abandoned = new CopyOnWriteArrayList<>();

    @AfterEach
    void tearDown() {
        queues.forEach(JobQueue::close);
        db.close();
    }

    private JobQueue newQueue() {
        JobQueue queue = JobsModule.queue(db.dataSource(), clock, ids, events, JobsModule.costLedger(db.dataSource()));
        queues.add(queue);
        return queue;
    }

    /** A review handler that records abandoned jobs, and runs the body when it runs. */
    private JobHandler recording(Handlers.Body body) {
        JobHandler run = Handlers.ai(body);
        return new JobHandler() {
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
        };
    }

    @Test
    void aJobCancelledWhileQueuedIsAbandoned() {
        // Not started: nothing claims the job, so it stays queued
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, recording((job, params, context) -> {}));
        Job job = queue.enqueue(review());

        assertThat(queue.cancel(job.id())).isTrue();

        assertThat(abandoned).containsExactly(job.id());
        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void aResumedJobCancelledBeforeItRunsAgainIsAbandoned() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, recording((job, params, context) -> {}));
        JobId interrupted = insertInterruptedReview();
        assertThat(queue.resume(interrupted)).isTrue();
        assertThat(queue.findById(interrupted).orElseThrow().status()).isEqualTo(JobStatus.QUEUED);

        assertThat(queue.cancel(interrupted)).isTrue();

        assertThat(abandoned).containsExactly(interrupted);
    }

    @Test
    void aRunningJobIsNotAbandonedItsHandlerEndsIt() throws Exception {
        JobQueue queue = newQueue();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch returned = new CountDownLatch(1);
        queue.registerHandler(JobType.REVIEW, recording((job, params, context) -> {
            started.countDown();
            Handlers.awaitCancel(context);
            returned.countDown();
        }));
        queue.start();
        Job job = queue.enqueue(review());
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(queue.cancel(job.id())).isTrue();

        assertThat(returned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(abandoned).isEmpty();
    }

    @Test
    void anEndedJobIsNotCancelledOrAbandoned() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, recording((job, params, context) -> {}));
        JobId interrupted = insertInterruptedReview();

        assertThat(queue.cancel(interrupted)).isFalse();

        assertThat(abandoned).isEmpty();
    }

    @Test
    void aFailingCleanupDoesNotUndoTheCancel() {
        JobQueue queue = newQueue();
        queue.registerHandler(JobType.REVIEW, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {}

            @Override
            public boolean isDeterministic() {
                return false;
            }

            @Override
            public void abandoned(JobId job) {
                throw new IllegalStateException("database locked");
            }
        });
        Job job = queue.enqueue(review());

        assertThat(queue.cancel(job.id())).isTrue();

        assertThat(queue.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    private JobId insertInterruptedReview() {
        JobId id = JobId.of(ids.next());
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, 'REVIEW', ?, ?, '{}', ?, 'INTERRUPTED', 1, ?)
                        """)
                .param(id.value())
                .param(PR)
                .param(HEAD)
                .param(id.value())
                .param(clock.instant().toString())
                .update();
        return id;
    }

    private static EnqueueRequest review() {
        return new EnqueueRequest(JobType.REVIEW, OptionalInt.of(PR), HEAD, "{}", JobPriority.USER);
    }
}
