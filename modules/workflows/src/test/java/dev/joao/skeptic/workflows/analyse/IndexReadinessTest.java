package dev.joao.skeptic.workflows.analyse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Each side's readiness from the index store and the queue: ready, pending, or failed for good. */
class IndexReadinessTest {
    private static final CommitSha A = CommitSha.of("a".repeat(40));
    private static final CommitSha B = CommitSha.of("b".repeat(40));

    private final MutableClock clock = new MutableClock(AnalyseHarness.NOW);
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA);
    private final JobQueue queue = JobsModule.queue(
            db.dataSource(),
            clock,
            new UlidGenerator(clock, new Random(2)),
            JobsModule.events(db.dataSource(), clock),
            JobsModule.costLedger(db.dataSource()));
    private final IndexStore store = new IndexStore(indexDb.dataSource());
    private final IndexReadiness readiness = IndexReadiness.of(indexDb.dataSource(), () -> queue);

    @AfterEach
    void tearDown() {
        queue.close();
        db.close();
        indexDb.close();
    }

    @Test
    void aCommitNotIndexedIsPendingAndQueuedOnlyWithALiveIndexJobOfIt() {
        IndexReadiness.Side side = readiness.of(A);
        assertThat(side.state()).isEqualTo(IndexReadiness.State.PENDING);
        assertThat(side.availability()).isEqualTo(IndexAvailability.NOT_INDEXED);
        assertThat(side.queued()).isFalse();
        assertThat(side.reason()).isEqualTo("it is not indexed");

        queue.submit(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), B.hex(), "{}", JobPriority.USER));
        assertThat(readiness.of(A).queued()).isFalse();
        readiness.request(A, JobPriority.POLLER);

        assertThat(readiness.of(A).queued()).isTrue();
        assertThat(readiness.of(A).reason()).isEqualTo("its index is queued");
        List<Job> index = queue.list(JobFilter.all()).stream()
                .filter(j -> j.headSha().filter(A.hex()::equals).isPresent())
                .toList();
        assertThat(index).singleElement().satisfies(j -> {
            assertThat(j.type()).isEqualTo(JobType.INDEX);
            assertThat(j.prNumber()).isEmpty();
            assertThat(j.params()).isEqualTo("{}");
            assertThat(j.priority()).isEqualTo(JobPriority.POLLER);
        });
    }

    @Test
    void aCommitIndexingIsPendingAndOneReadyIsReady() {
        long run = store.begin(A, clock.instant());
        assertThat(readiness.of(A))
                .isEqualTo(new IndexReadiness.Side(
                        A, IndexReadiness.State.PENDING, IndexAvailability.INDEXING, true, "it is being indexed"));

        store.ready(run, completion(), clock.instant());
        assertThat(readiness.of(A))
                .isEqualTo(new IndexReadiness.Side(
                        A, IndexReadiness.State.READY, IndexAvailability.READY, false, "indexed"));
    }

    @Test
    void aFailedIndexIsUnavailableButOneOnlyStoppedIsPending() {
        store.failed(store.begin(A, clock.instant()), "INDEX_FAILED: out of memory", clock.instant());
        assertThat(readiness.of(A))
                .isEqualTo(new IndexReadiness.Side(
                        A, IndexReadiness.State.UNAVAILABLE, IndexAvailability.FAILED, false, "its index failed"));

        store.failed(store.begin(B, clock.instant()), IndexStore.CANCELLED, clock.instant());
        IndexReadiness.Side stopped = readiness.of(B);
        assertThat(stopped.state()).isEqualTo(IndexReadiness.State.PENDING);
        assertThat(stopped.availability()).isEqualTo(IndexAvailability.FAILED);
        assertThat(stopped.queued()).isFalse();
        assertThat(stopped.reason()).isEqualTo("its index was stopped and runs again");
        queue.submit(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), B.hex(), "{}", JobPriority.USER));
        assertThat(readiness.of(B).queued()).isTrue();
    }

    private static IndexStore.Completion completion() {
        return new IndexStore.Completion(1, 0, 1.0, 0, Map.of(), List.of(), 0, Optional.empty(), OptionalLong.empty());
    }
}
