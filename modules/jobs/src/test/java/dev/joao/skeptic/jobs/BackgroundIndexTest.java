package dev.joao.skeptic.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.jobs.internal.JobEventsImpl;
import dev.joao.skeptic.store.TestDatabase;
import java.time.Duration;
import java.util.List;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Index jobs run below every other deterministic job and one at a time, by the queue (wave M3 review, WF4-1): a
 * waiting index never holds a worker, so an export the user asks for after a few syncs runs at once.
 */
class BackgroundIndexTest {
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final MutableClock clock = new MutableClock();
    private final JobEventsImpl events = new JobEventsImpl(db.dataSource(), clock);
    private final JobQueue queue = JobsModule.queue(
            db.dataSource(),
            clock,
            new UlidGenerator(clock, new Random(21)),
            events,
            JobsModule.costLedger(db.dataSource()));

    private final List<JobId> started = new CopyOnWriteArrayList<>();
    private final AtomicInteger indexing = new AtomicInteger();
    private final AtomicInteger mostIndexing = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void tearDown() {
        release.countDown();
        queue.close();
        db.close();
    }

    private void register() {
        queue.registerHandler(JobType.INDEX, Handlers.deterministic((job, params, context) -> {
            started.add(job);
            mostIndexing.accumulateAndGet(indexing.incrementAndGet(), Math::max);
            try {
                // The first index runs until released, as a long child JVM would
                release.await(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                indexing.decrementAndGet();
            }
        }));
        queue.registerHandler(JobType.EXPORT, Handlers.deterministic((job, params, context) -> started.add(job)));
    }

    private Job index(int n) {
        return queue.enqueue(
                new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), "%040x".formatted(n), "{}", JobPriority.USER));
    }

    @Test
    void anExportEnqueuedAfterTenIndexJobsRunsBeforeThemWhileTheFirstIndexRuns() {
        register();
        queue.start();
        List<Job> indexes = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            indexes.add(index(i));
            clock.advance(Duration.ofSeconds(1));
        }
        await("the first index to run", () -> !started.isEmpty());

        Job export = queue.enqueue(new EnqueueRequest(JobType.EXPORT, OptionalInt.of(7), "", "{}", JobPriority.USER));

        await(
                "the export to end",
                () -> queue.findById(export.id()).orElseThrow().status() == JobStatus.SUCCEEDED);
        assertThat(started).containsExactly(indexes.getFirst().id(), export.id());

        release.countDown();
        await("every index to end", () -> started.size() == 11);
        assertThat(mostIndexing.get()).as("one index at a time").isEqualTo(1);
        assertThat(started.subList(2, 11))
                .containsExactlyElementsOf(
                        indexes.subList(1, 10).stream().map(Job::id).toList());
    }

    @Test
    void anExportQueuedAfterAnIndexRunsFirstWhenOneWorkerFrees() {
        // Wave M3b review, N19-5: one at a time alone frees a worker, so only this scenario pins "claimed last". Both
        // workers busy, an index queued before an export: the worker that frees takes the export
        List<CountDownLatch> syncs = List.of(new CountDownLatch(1), new CountDownLatch(1));
        register();
        queue.registerHandler(JobType.SYNC, Handlers.deterministic((job, params, context) -> {
            started.add(job);
            int pr = queue.findById(job).orElseThrow().prNumber().orElseThrow();
            syncs.get(pr - 1).await(WAIT.toMillis(), TimeUnit.MILLISECONDS);
        }));
        queue.start();
        for (int pr = 1; pr <= 2; pr++) {
            queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(pr), "", "{}", JobPriority.USER));
            clock.advance(Duration.ofSeconds(1));
        }
        await("both workers to be busy", () -> started.size() == 2);
        Job index = index(1);
        clock.advance(Duration.ofSeconds(1));
        Job export = queue.enqueue(new EnqueueRequest(JobType.EXPORT, OptionalInt.of(7), "", "{}", JobPriority.USER));

        syncs.getFirst().countDown();

        // The worker runs the export, then the index, which waits for release
        await("the freed worker to take both", () -> started.size() == 4);
        assertThat(started.subList(2, 4)).containsExactly(export.id(), index.id());
        syncs.getLast().countDown();
    }

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what);
            }
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }
}
