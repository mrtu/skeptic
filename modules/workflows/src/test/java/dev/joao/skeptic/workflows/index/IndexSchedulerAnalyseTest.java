package dev.joao.skeptic.workflows.index;

import static dev.joao.skeptic.workflows.index.IndexHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.plan.Plan;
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
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.analyse.AnalyseTrigger;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.IndexReadiness;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The index scheduler's analyse hook (WF-5): the analyse of a synced PR head is enqueued once the last of its
 * merge-base and head becomes ready, at once after a sync when both already are, once per (PR, head), and never for a
 * head already analysed.
 */
class IndexSchedulerAnalyseTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha HEAD = CommitSha.of("1".repeat(40));
    private static final CommitSha MERGE_BASE = CommitSha.of("2".repeat(40));
    private static final CommitSha BASE_TIP = CommitSha.of("3".repeat(40));
    private static final CommitSha ELSEWHERE = CommitSha.of("4".repeat(40));

    private final MutableClock clock = new MutableClock(TestIndexMains.NOW);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(7));
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    private final JobEventStream events = JobsModule.events(db.dataSource(), clock);
    private final JobQueue queue =
            JobsModule.queue(db.dataSource(), clock, ids, events, JobsModule.costLedger(db.dataSource()));
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("m1", List.of(), Map.of("a.txt", "1"))
            .ref(IndexPruner.MASTER, "m1")
            .build());
    private final IndexScheduler scheduler = new IndexScheduler(
            new IndexScheduler.Ports(() -> queue, snapshots, git, indexDb.dataSource()),
            new IndexPruner(new IndexPruner.Ports(
                    snapshots, new InMemoryFindings(git, git, ids), () -> queue, git, indexDb.dataSource())));
    private final IndexStore store = new IndexStore(indexDb.dataSource());
    private final AnalyseTrigger trigger = new AnalyseTrigger(
            () -> queue, snapshots, IndexReadiness.of(indexDb.dataSource(), () -> queue), db.dataSource());

    @AfterEach
    void tearDown() {
        scheduler.close();
        queue.close();
        db.close();
        indexDb.close();
    }

    @Test
    void aSyncWhoseSidesAreBothIndexedEnqueuesItsAnalyseAtItsPriority() {
        scheduler.analyseWith(trigger);
        ready(HEAD);
        ready(MERGE_BASE);
        snapshot(HEAD);

        assertThat(scheduler.afterSync(succeededSync())).isEmpty();

        Job analyse = analyseJobs().getFirst();
        assertThat(analyseJobs()).hasSize(1);
        assertThat(analyse.prNumber()).hasValue(PR.value());
        assertThat(analyse.headSha()).contains(HEAD.hex());
        assertThat(analyse.params()).isEqualTo("{}");
        assertThat(analyse.priority()).isEqualTo(JobPriority.POLLER);
    }

    @Test
    void aSyncWithASideNotIndexedEnqueuesTheIndexButNoAnalyse() {
        scheduler.analyseWith(trigger);
        ready(HEAD);
        snapshot(HEAD);

        assertThat(scheduler.afterSync(succeededSync())).containsExactly(MERGE_BASE);

        assertThat(analyseJobs()).isEmpty();
    }

    @Test
    void theIndexThatMakesTheLastSideReadyEnqueuesTheAnalyseOnce() {
        scheduler.analyseWith(trigger);
        snapshot(HEAD);
        ready(HEAD);
        JobId firstIndex = succeededIndex(HEAD);
        scheduler.afterIndex(firstIndex);
        assertThat(analyseJobs()).as("the merge-base is not indexed yet").isEmpty();

        ready(MERGE_BASE);
        JobId last = succeededIndex(MERGE_BASE);
        scheduler.afterIndex(last);
        scheduler.afterIndex(last);

        assertThat(analyseJobs()).hasSize(1).allSatisfy(j -> {
            assertThat(j.headSha()).contains(HEAD.hex());
            assertThat(j.priority()).isEqualTo(JobPriority.NIGHTLY);
        });
    }

    @Test
    void anIndexNoLatestSnapshotPinsAFailedIndexOrNoHookEnqueueNothing() {
        snapshot(HEAD);
        ready(HEAD);
        ready(MERGE_BASE);
        JobId index = succeededIndex(MERGE_BASE);

        scheduler.afterIndex(index);
        assertThat(analyseJobs()).as("no hook").isEmpty();

        scheduler.analyseWith(trigger);
        ready(ELSEWHERE);
        scheduler.afterIndex(succeededIndex(ELSEWHERE));
        scheduler.afterIndex(failedIndex(MERGE_BASE));
        scheduler.afterIndex(succeededSync());
        assertThat(analyseJobs()).isEmpty();

        // A new head: its analyse, never the older head's
        snapshot(ELSEWHERE);
        scheduler.afterIndex(index);
        assertThat(analyseJobs())
                .singleElement()
                .satisfies(j -> assertThat(j.headSha()).contains(ELSEWHERE.hex()));
    }

    @Test
    void aHeadAlreadyAnalysedWithBothSidesReadyIsNotEnqueuedAgain() {
        scheduler.analyseWith(trigger);
        snapshot(HEAD);
        ready(HEAD);
        ready(MERGE_BASE);
        db.jdbc().sql("""
                        INSERT INTO analyse_stage (pr, head_sha, stage, index_state, payload_json, job_id,
                            completed_at)
                        VALUES (?, ?, 'facts', 'READY/READY', '{}', 'J', '2026-12-11T10:00:00Z')
                        """).params(PR.value(), HEAD.hex()).update();
        StoredPlans.sqlite(db.dataSource())
                .save(new AnalysedPlan(
                        new Plan(PR, HEAD, List.of(), List.of(), List.of()),
                        MERGE_BASE,
                        IndexAvailability.READY,
                        IndexAvailability.READY,
                        JobId.of(ids.next()),
                        clock.instant()));

        scheduler.afterIndex(succeededIndex(MERGE_BASE));
        assertThat(analyseJobs()).isEmpty();

        // Analysed while an index had failed: analysed again now both are ready
        db.jdbc().sql("UPDATE analyse_stage SET index_state = 'READY/FAILED'").update();
        scheduler.afterIndex(succeededIndex(MERGE_BASE));
        assertThat(analyseJobs()).hasSize(1);
    }

    @Test
    void aHeadWhoseFactsStageCompletedButWhosePlanWentIsEnqueuedAgain() {
        scheduler.analyseWith(trigger);
        snapshot(HEAD);
        ready(HEAD);
        ready(MERGE_BASE);
        db.jdbc().sql("""
                        INSERT INTO analyse_stage (pr, head_sha, stage, index_state, payload_json, job_id,
                            completed_at)
                        VALUES (?, ?, 'facts', 'READY/READY', '{}', 'J', '2026-12-11T10:00:00Z')
                        """).params(PR.value(), HEAD.hex()).update();

        scheduler.afterIndex(succeededIndex(MERGE_BASE));

        assertThat(analyseJobs()).hasSize(1);
    }

    @Test
    void anIndexJobThatSucceedsThroughTheQueueEnqueuesTheAnalyse() {
        List<Job> analysed = new CopyOnWriteArrayList<>();
        snapshot(HEAD);
        ready(MERGE_BASE);
        queue.registerHandler(JobType.INDEX, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                ready(HEAD);
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });
        queue.registerHandler(JobType.ANALYSE, new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                analysed.add(queue.findById(job).orElseThrow());
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }
        });
        scheduler.analyseWith(trigger);
        scheduler.subscribe(events);
        queue.start();

        queue.submit(new EnqueueRequest(JobType.INDEX, OptionalInt.empty(), HEAD.hex(), "{}", JobPriority.USER));

        await("the analyse to run", () -> analysed.size() == 1);
        assertThat(analysed.getFirst().headSha()).contains(HEAD.hex());
        assertThat(analysed.getFirst().priority()).isEqualTo(JobPriority.USER);
    }

    private JobId succeededSync() {
        JobId id = insertJob("SYNC", PR.value(), null, "SUCCEEDED", 2);
        stage(id, "refs", SyncParams.serialise(new SyncParams(PR, HEAD, BASE_TIP, "master", List.of())));
        stage(id, "job-clone", MERGE_BASE.hex());
        return id;
    }

    private JobId succeededIndex(CommitSha commit) {
        return insertJob("INDEX", null, commit.hex(), "SUCCEEDED", 3);
    }

    private JobId failedIndex(CommitSha commit) {
        return insertJob("INDEX", null, commit.hex(), "FAILED", 3);
    }

    private JobId insertJob(String type, @Nullable Integer pr, @Nullable String head, String status, int priority) {
        JobId id = JobId.of(ids.next());
        clock.advance(Duration.ofSeconds(1));
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, ?, ?, ?, '{}', ?, ?, ?, ?)
                        """)
                .param(id.value())
                .param(type)
                .param(pr)
                .param(head)
                .param(id.value())
                .param(status)
                .param(priority)
                .param(clock.instant().toString())
                .update();
        return id;
    }

    private void stage(JobId job, String stage, String payload) {
        db.jdbc()
                .sql("INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, ?, 'SUCCEEDED', ?)")
                .params(job.value(), stage, payload)
                .update();
    }

    private void snapshot(CommitSha head) {
        PrContext context = new PrContext(
                PR, "t", "a", "", "OPEN", "master", MERGE_BASE, List.of(), List.of(), List.of(), List.of());
        clock.advance(Duration.ofSeconds(1));
        snapshots.save(new PrSnapshot(
                PR,
                "t",
                "a",
                "https://example/pull/101",
                "master",
                head,
                MERGE_BASE,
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

    private List<Job> analyseJobs() {
        return queue.list(JobFilter.all()).stream()
                .filter(j -> j.type() == JobType.ANALYSE)
                .filter(j -> j.status() == JobStatus.QUEUED || j.status().isTerminal())
                .toList();
    }
}
