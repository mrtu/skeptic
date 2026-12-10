package dev.joao.skeptic.workflows.index;

import static dev.joao.skeptic.workflows.index.IndexHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Which commits get indexed: after a sync succeeds, and nightly. Deduplicated by commit, never a ready one. */
class IndexSchedulerTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("1".repeat(40));
    private static final CommitSha MERGE_BASE = CommitSha.of("2".repeat(40));
    private static final CommitSha BASE_TIP = CommitSha.of("3".repeat(40));

    private final MutableClock clock = new MutableClock(TestIndexMains.NOW);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(3));
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase jobsDb = TestDatabase.create(JobsModule.SCHEMA);
    private final JobEventStream events = JobsModule.events(jobsDb.dataSource(), clock);
    private final JobQueue queue =
            JobsModule.queue(jobsDb.dataSource(), clock, ids, events, JobsModule.costLedger(jobsDb.dataSource()));
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("m1", List.of(), Map.of("a.txt", "1"))
            .ref(IndexPruner.MASTER, "m1")
            .build());
    private final FindingQuery findings = new InMemoryFindings(git, git, ids);
    private final IndexScheduler scheduler = new IndexScheduler(
            new IndexScheduler.Ports(() -> queue, snapshots, git, indexDb.dataSource()),
            new IndexPruner(new IndexPruner.Ports(snapshots, findings, () -> queue, git, indexDb.dataSource())));
    private final IndexStore store = new IndexStore(indexDb.dataSource());

    @AfterEach
    void tearDown() {
        scheduler.close();
        queue.close();
        jobsDb.close();
        indexDb.close();
    }

    @Test
    void aSyncThatSucceedsEnqueuesTheIndexOfItsHeadAndMergeBaseAtItsPriority() {
        List<Job> indexed = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.SYNC, sync(false));
        queue.registerHandler(JobType.INDEX, recording(indexed));
        scheduler.subscribe(events);
        queue.start();

        queue.submit(new EnqueueRequest(JobType.SYNC, OptionalInt.of(PR.value()), "", "{}", JobPriority.POLLER));

        await("both commits indexed", () -> indexed.size() == 2);
        assertThat(indexed)
                .extracting(j -> j.headSha().orElseThrow())
                .containsExactlyInAnyOrder(HEAD.hex(), MERGE_BASE.hex());
        assertThat(indexed).allSatisfy(j -> {
            assertThat(j.priority()).isEqualTo(JobPriority.POLLER);
            assertThat(j.prNumber()).isEmpty();
            assertThat(j.params()).isEqualTo("{}");
        });
    }

    @Test
    void aSyncThatFailsEnqueuesNothing() {
        List<Job> indexed = new CopyOnWriteArrayList<>();
        queue.registerHandler(JobType.SYNC, sync(true));
        queue.registerHandler(JobType.INDEX, recording(indexed));
        scheduler.subscribe(events);
        queue.start();

        Job sync =
                queue.enqueue(new EnqueueRequest(JobType.SYNC, OptionalInt.of(PR.value()), "", "{}", JobPriority.USER));
        await("the sync to fail", () -> queue.findById(sync.id()).orElseThrow().status() == JobStatus.FAILED);
        // Waits for anything the scheduler's thread was handed
        scheduler.close();

        assertThat(indexJobs()).isEmpty();
        assertThat(scheduler.afterSync(sync.id())).isEmpty();
    }

    @Test
    void afterSyncReadsThePinnedHeadAndTheSnapshotsMergeBase() {
        JobId sync = succeededSync(Optional.of(MERGE_BASE));
        snapshot(PR, "OPEN", HEAD, MERGE_BASE);

        assertThat(scheduler.afterSync(sync)).containsExactly(HEAD, MERGE_BASE);

        assertThat(indexJobs())
                .extracting(j -> j.headSha().orElseThrow())
                .containsExactlyInAnyOrder(HEAD.hex(), MERGE_BASE.hex());
    }

    @Test
    void withoutASnapshotTheMergeBaseComesFromTheJobCloneStage() {
        JobId sync = succeededSync(Optional.of(MERGE_BASE));

        assertThat(scheduler.afterSync(sync)).containsExactly(HEAD, MERGE_BASE);
    }

    @Test
    void aCommitSharedByTwoSyncsIsIndexedOnceAndAReadyOneNotAtAll() {
        JobId first = succeededSync(Optional.of(MERGE_BASE));
        JobId second = succeededSync(Optional.of(MERGE_BASE));
        ready(HEAD);

        assertThat(scheduler.afterSync(first)).containsExactly(MERGE_BASE);
        assertThat(scheduler.afterSync(second)).containsExactly(MERGE_BASE);

        assertThat(indexJobs()).extracting(j -> j.headSha().orElseThrow()).containsExactly(MERGE_BASE.hex());
    }

    @Test
    void jobsOtherThanASucceededSyncAreIgnored() {
        Job index = queue.enqueue(
                new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), HEAD.hex(), "{}", JobPriority.USER));

        assertThat(scheduler.afterSync(index.id())).isEmpty();
        assertThat(scheduler.afterSync(JobId.of(ids.next()))).isEmpty();
    }

    @Test
    void nightlyPrunesThenEnqueuesMastersTipAndTheOpenPrsCommitsNotReady() {
        CommitSha closedHead = CommitSha.of("4".repeat(40));
        CommitSha closedBase = CommitSha.of("5".repeat(40));
        snapshot(PR, "OPEN", HEAD, MERGE_BASE);
        snapshot(PrNumber.of(102), "CLOSED", closedHead, closedBase);
        ready(MERGE_BASE);
        ready(closedHead);

        IndexScheduler.Nightly nightly = scheduler.nightly();

        assertThat(nightly.pruned().pruned()).containsExactly(closedHead);
        assertThat(nightly.enqueued()).containsExactly(git.sha("m1"), HEAD);
        assertThat(indexJobs()).allSatisfy(j -> assertThat(j.priority()).isEqualTo(JobPriority.NIGHTLY));
        assertThat(store.commits()).containsExactly(MERGE_BASE);
    }

    @Test
    void enqueueSkipsReadyCommitsAndTheQueueDeduplicatesTheRest() {
        ready(HEAD);

        assertThat(scheduler.enqueue(Set.of(HEAD, MERGE_BASE), JobPriority.USER))
                .containsExactly(MERGE_BASE);
        assertThat(scheduler.enqueue(Set.of(MERGE_BASE), JobPriority.USER)).containsExactly(MERGE_BASE);

        assertThat(indexJobs()).hasSize(1);
    }

    @Test
    void aCommitWhoseLatestRunFailedIsNotEnqueuedAgain() {
        // Wave M3 review, WF4-4: a head whose index times out got a new run after every sync and every night
        long run = store.begin(HEAD, clock.instant());
        store.failed(run, "ran longer than PT15M", clock.instant());

        assertThat(scheduler.enqueue(Set.of(HEAD, MERGE_BASE), JobPriority.USER))
                .containsExactly(MERGE_BASE);

        assertThat(indexJobs()).extracting(j -> j.headSha().orElseThrow()).containsExactly(MERGE_BASE.hex());
    }

    @Test
    void aCancelledOrInterruptedRunIsNotAFailureAndIsEnqueuedAgain() {
        // Wave M3b review, NX-3: a cancel failed the run, and a failed commit was never indexed again by itself
        CommitSha other = CommitSha.of("4".repeat(40));
        store.begin(HEAD, clock.instant());
        assertThat(store.failIndexing(IndexStore.CANCELLED, clock.instant())).isEqualTo(1);
        store.begin(MERGE_BASE, clock.instant());
        assertThat(store.failInterrupted(clock.instant())).isEqualTo(1);
        store.failed(store.begin(other, clock.instant()), "ran longer than PT15M", clock.instant());

        assertThat(scheduler.enqueue(new java.util.LinkedHashSet<>(List.of(HEAD, MERGE_BASE, other)), JobPriority.USER))
                .containsExactly(HEAD, MERGE_BASE);
    }

    @Test
    void aRunThatFailedOnABusyIndexDatabaseIsEnqueuedAgain() {
        // NX-4: a prune beside an index child can hold index.db past the child's busy timeout. Not the commit's fault
        long run = store.begin(HEAD, clock.instant());
        store.failed(
                run,
                "The index process exited with status 1 without a report: org.sqlite.SQLiteException:"
                        + " [SQLITE_BUSY] The database file is locked (database is locked)",
                clock.instant());

        assertThat(scheduler.enqueue(Set.of(HEAD), JobPriority.USER)).containsExactly(HEAD);
    }

    @Test
    void aSkippedFailedCommitIsLogged() {
        // NX-3: the skip was silent, so a head left unindexed said nothing anywhere
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger(IndexScheduler.class.getName());
        List<String> logged = new CopyOnWriteArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logged.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        logger.addHandler(handler);
        try {
            store.failed(store.begin(HEAD, clock.instant()), "ran longer than PT15M", clock.instant());

            scheduler.enqueue(Set.of(HEAD), JobPriority.USER);
        } finally {
            logger.removeHandler(handler);
        }

        assertThat(logged)
                .anySatisfy(m -> assertThat(m).contains(HEAD.shortHex()).contains("ran longer than PT15M"));
    }

    /** A SYNC handler that pins the head, as the real one does, and saves the snapshot, or fails. */
    private JobHandler sync(boolean fail) {
        return new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                context.completeStage(
                        "refs",
                        Optional.of(SyncParams.serialise(new SyncParams(PR, HEAD, BASE_TIP, "master", List.of()))));
                if (fail) {
                    throw new IllegalStateException("the sync failed");
                }
                context.completeStage("job-clone", Optional.of(MERGE_BASE.hex()));
                snapshot(PR, "OPEN", HEAD, MERGE_BASE);
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        };
    }

    /** An INDEX handler that records the queue's view of each job it runs. */
    private JobHandler recording(List<Job> indexed) {
        return new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                indexed.add(queue.findById(job).orElseThrow());
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        };
    }

    /** A SYNC job that succeeded with the given stages, written as the queue writes them. */
    private JobId succeededSync(Optional<CommitSha> jobCloneMergeBase) {
        JobId id = JobId.of(ids.next());
        clock.advance(Duration.ofSeconds(1));
        jobsDb.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, 'SYNC', ?, NULL, '{}', ?, 'SUCCEEDED', 2, ?)
                        """)
                .param(id.value())
                .param(PR.value())
                .param(id.value())
                .param(clock.instant().toString())
                .update();
        stage(id, "refs", SyncParams.serialise(new SyncParams(PR, HEAD, BASE_TIP, "master", List.of())));
        jobCloneMergeBase.ifPresent(mb -> stage(id, "job-clone", mb.hex()));
        return id;
    }

    private void stage(JobId job, String stage, String payload) {
        jobsDb.jdbc()
                .sql("INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, ?, 'SUCCEEDED', ?)")
                .params(job.value(), stage, payload)
                .update();
    }

    private void snapshot(PrNumber pr, String state, CommitSha head, CommitSha mergeBase) {
        PrContext context =
                new PrContext(pr, "t", "a", "", state, "master", mergeBase, List.of(), List.of(), List.of(), List.of());
        clock.advance(Duration.ofSeconds(1));
        snapshots.save(new PrSnapshot(
                pr,
                "t",
                "a",
                "https://example/pull/" + pr,
                "master",
                head,
                mergeBase,
                BASE_TIP,
                clock.instant(),
                context));
    }

    private void ready(CommitSha commit) {
        long id = store.begin(commit, clock.instant());
        store.ready(
                id,
                new IndexStore.Completion(1, 0, 1.0, 0, Map.of(), List.of(), 0, Optional.empty(), OptionalLong.empty()),
                clock.instant());
    }

    private List<Job> indexJobs() {
        return queue.list(JobFilter.all()).stream()
                .filter(j -> j.type() == JobType.INDEX)
                .toList();
    }
}
