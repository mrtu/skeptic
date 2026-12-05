package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The public factories and read APIs, used the way the app uses them. */
final class JobsModuleTest {
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final JobEventStream events = JobsModule.events(db.dataSource(), clock);
    private final JobQueue queue = JobsModule.queue(
            db.dataSource(),
            clock,
            new UlidGenerator(clock, new Random(7)),
            events,
            JobsModule.costLedger(db.dataSource()));

    @AfterEach
    void tearDown() {
        queue.close();
        db.close();
    }

    @Test
    void eventsCanBeReadAfterASequenceAndFollowed() {
        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(1), "h", "{}", JobPriority.USER));
        List<JobEvent> seen = new CopyOnWriteArrayList<>();
        JobEventStream.Subscription subscription = events.subscribe(seen::add);
        JobEventStream.Subscription failing = events.subscribe(e -> {
            throw new IllegalStateException("listener bug");
        });

        events.emit(job.id(), "a", "first");
        events.emit(job.id(), "b", "second", OptionalLong.of(42));
        subscription.close();
        failing.close();
        events.emit(job.id(), "c", "third");

        List<JobEvent> all = events.after(job.id(), 0);
        List<Long> sequences = all.stream().map(JobEvent::sequence).toList();
        assertThat(sequences).isSorted().doesNotHaveDuplicates();
        assertThat(all.stream().map(JobEvent::type)).endsWith("a", "b", "c");
        JobEvent second =
                all.stream().filter(e -> e.type().equals("b")).findFirst().orElseThrow();
        assertThat(second.traceOffset()).isEqualTo(OptionalLong.of(42));
        assertThat(events.after(job.id(), second.sequence()))
                .extracting(JobEvent::type)
                .containsExactly("c");
        assertThat(seen).extracting(JobEvent::type).containsExactly("a", "b");
        assertThat(events.after(JobId.of("01JDNXSXCHJB0000000000000Z"), 0)).isEmpty();
    }

    @Test
    void stagesAreReadBackInOrder() throws Exception {
        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                context.completeStage("refs", Optional.of("{\"head\":\"x\"}"));
                context.completeStage("clone");
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });
        queue.start();
        Job job = queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(1), "h", "{}", JobPriority.USER));
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (queue.findById(job.id()).orElseThrow().status() != JobStatus.SUCCEEDED && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }

        List<StageResult> stages = queue.stages(job.id());
        assertThat(stages).extracting(StageResult::stage).containsExactly("refs", "clone");
        assertThat(stages.getFirst().status()).isEqualTo("SUCCEEDED");
        assertThat(stages.getFirst().payload()).contains("{\"head\":\"x\"}");
        assertThat(queue.stages(JobId.of("01JDNXSXCHJB0000000000000Z"))).isEmpty();
    }

    @Test
    void twoDeterministicJobsRunAtOnce() throws Exception {
        java.util.concurrent.CountDownLatch bothRunning = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        queue.registerHandler(JobType.SYNC, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                bothRunning.countDown();
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });
        queue.start();
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(1), "h", "{}", JobPriority.USER));
        queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(2), "h", "{}", JobPriority.USER));

        assertThat(bothRunning.await(3, java.util.concurrent.TimeUnit.SECONDS))
                .as("DESIGN §5.3: two deterministic workers")
                .isTrue();
        release.countDown();
    }

    @Test
    void jobsWithoutAPrAreDeduplicatedToo() {
        Job first = queue.enqueue(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), "h", "{}", JobPriority.USER));
        Job again = queue.enqueue(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), "h", "{}", JobPriority.USER));
        Job other = queue.enqueue(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), "h2", "{}", JobPriority.USER));

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(other.id()).isNotEqualTo(first.id());
    }
}
