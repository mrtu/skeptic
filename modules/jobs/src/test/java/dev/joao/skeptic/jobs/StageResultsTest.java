package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.CostLedgerImpl;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.jobs.internal.JobQueueImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StageResultsTest {

    private TestDatabase db;
    private MutableClock clock;
    private JobQueueImpl queue;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(JobsModule.SCHEMA);
        clock = new MutableClock();
        UlidGenerator ulidGenerator = new UlidGenerator(clock, new Random(42));
        JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
        CostLedgerImpl costLedger = new CostLedgerImpl(db.dataSource());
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
    void records_stage_completion() throws Exception {
        CountDownLatch done = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                context.completeStage("fetch");
                context.completeStage("record", Optional.of("{\"count\":5}"));
                done.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();

        // Verify stages were recorded
        int stageCount = db.jdbc()
                .sql("SELECT COUNT(*) FROM stage_result WHERE job_id = ?")
                .param(job.id().value())
                .query(Integer.class)
                .single();

        assertThat(stageCount).isEqualTo(2);

        String payload = db.jdbc()
                .sql("SELECT payload_json FROM stage_result WHERE job_id = ? AND stage = 'record'")
                .param(job.id().value())
                .query(String.class)
                .single();

        assertThat(payload).isEqualTo("{\"count\":5}");
    }

    @Test
    void skips_completed_stages_on_resume() throws Exception {
        AtomicInteger fetchCount = new AtomicInteger(0);
        CountDownLatch firstRunStarted = new CountDownLatch(1);
        CountDownLatch blockFirstRun = new CountDownLatch(1);
        CountDownLatch secondRun = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                if (!context.isStageComplete("fetch")) {
                    fetchCount.incrementAndGet();
                    context.completeStage("fetch");
                    firstRunStarted.countDown();
                    blockFirstRun.await(); // Simulates job being interrupted mid-execution
                }

                if (!context.isStageComplete("process")) {
                    context.completeStage("process");
                }

                secondRun.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        // Wait for first run to complete fetch stage
        assertThat(firstRunStarted.await(2, TimeUnit.SECONDS)).isTrue();

        // Close queue while job is still running (simulates crash after fetch stage)
        queue.close();

        JobQueueImpl newQueue = new JobQueueImpl(
                db.dataSource(),
                clock,
                new UlidGenerator(clock, new Random(42)),
                new JobEventsImpl(db.dataSource(), clock),
                new CostLedgerImpl(db.dataSource()));

        newQueue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                // This time succeed
                if (!context.isStageComplete("fetch")) {
                    fetchCount.incrementAndGet();
                    context.completeStage("fetch");
                }

                if (!context.isStageComplete("process")) {
                    context.completeStage("process");
                }

                secondRun.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        newQueue.start();

        // Second run should skip fetch stage
        assertThat(secondRun.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(fetchCount.get()).isEqualTo(1); // fetch only ran once

        newQueue.close();
    }

    @Test
    void resume_data_available() throws Exception {
        CountDownLatch done = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                context.completeStage("stage1", Optional.of("{\"data\":42}"));

                Optional<String> data = context.resumeData("stage1");
                assertThat(data).hasValue("{\"data\":42}");

                done.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void resume_data_absent_for_incomplete_stage() throws Exception {
        CountDownLatch done = new CountDownLatch(1);

        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                Optional<String> data = context.resumeData("not-completed");
                assertThat(data).isEmpty();
                assertThat(context.isStageComplete("not-completed")).isFalse();
                done.countDown();
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });

        queue.start();

        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(100), "head1", "{}", JobPriority.USER));

        assertThat(done.await(2, TimeUnit.SECONDS)).isTrue();
    }
}
