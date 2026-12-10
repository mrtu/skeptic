package dev.joao.skeptic.workflows.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Master's index is the tips the nightly indexed, not the newest indexed commits on master, which are usually PR
 * merge-bases (wave M3 review, WF4-3). A git that fails skips master rather than the whole nightly.
 */
class MasterTipsTest {
    private final MutableClock clock = new MutableClock(TestIndexMains.NOW);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(11));
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase jobsDb = TestDatabase.create(JobsModule.SCHEMA);
    private final IndexStore store = new IndexStore(indexDb.dataSource());
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final JobQueue queue = JobsModule.queue(
            jobsDb.dataSource(), clock, ids, new RecordingJobEvents(clock), JobsModule.costLedger(jobsDb.dataSource()));
    private final InMemoryGit repo = InMemoryGit.of(RepoSpec.builder()
            .commit("m1", List.of(), Map.of("a.txt", "1"))
            .change("m2", "m1", Map.of("a.txt", "2"))
            .change("m3", "m2", Map.of("a.txt", "3"))
            .change("m4", "m3", Map.of("a.txt", "4"))
            .build());
    private final AtomicReference<CommitSha> tip = new AtomicReference<>(repo.sha("m2"));
    private final AtomicBoolean gitFails = new AtomicBoolean();
    private final GitObjects git = movingMaster();
    private final IndexPruner pruner = new IndexPruner(new IndexPruner.Ports(
            snapshots, new InMemoryFindings(git, repo, ids), () -> queue, git, indexDb.dataSource()));
    private final IndexScheduler scheduler =
            new IndexScheduler(new IndexScheduler.Ports(() -> queue, snapshots, git, indexDb.dataSource()), pruner);

    @AfterEach
    void tearDown() {
        scheduler.close();
        queue.close();
        jobsDb.close();
        indexDb.close();
    }

    @Test
    void theNextNightlyKeepsThePreviousNightlysTipNotTheMergeBasesIndexedSince() {
        // Monday: the nightly indexes m2
        assertThat(scheduler.nightly().enqueued()).containsExactly(repo.sha("m2"));
        ready(repo.sha("m2"));
        indexJobsSucceeded();
        // That day two PRs on m1 and m3 are synced and indexed, then merged
        snapshot(1, repo.sha("m1"));
        snapshot(2, repo.sha("m3"));
        ready(repo.sha("m1"));
        ready(repo.sha("m3"));

        // Tuesday: master moved to m4
        tip.set(repo.sha("m4"));
        IndexScheduler.Nightly tuesday = scheduler.nightly();

        assertThat(tuesday.pruned().pruned()).containsExactlyInAnyOrder(repo.sha("m1"), repo.sha("m3"));
        assertThat(store.commits()).containsExactly(repo.sha("m2"));
        assertThat(tuesday.enqueued()).containsExactly(repo.sha("m4"));
    }

    @Test
    void aFailedNightlyNeverCostsTheLastReadyMasterIndex() {
        // Wave M3b review, N19-4: tips are recorded when enqueued, so Wednesday kept m4 and m3, whose index failed,
        // and pruned m2, the only ready index of master
        assertThat(scheduler.nightly().enqueued()).containsExactly(repo.sha("m2"));
        ready(repo.sha("m2"));
        indexJobsSucceeded();
        tip.set(repo.sha("m3"));
        assertThat(scheduler.nightly().enqueued()).containsExactly(repo.sha("m3"));
        failed(repo.sha("m3"));
        indexJobsSucceeded();
        tip.set(repo.sha("m4"));

        IndexScheduler.Nightly wednesday = scheduler.nightly();

        assertThat(wednesday.pruned().keep()).contains(repo.sha("m2"), repo.sha("m4"));
        assertThat(wednesday.pruned().pruned()).containsExactly(repo.sha("m3"));
        assertThat(store.commits()).containsExactly(repo.sha("m2"));
    }

    @Test
    void theLatestTwoReadyTipsAndTheOneBeingIndexedAreKept() {
        for (String m : List.of("m1", "m2", "m3")) {
            tip.set(repo.sha(m));
            scheduler.nightly();
            ready(repo.sha(m));
            indexJobsSucceeded();
        }
        tip.set(repo.sha("m4"));

        IndexScheduler.Nightly next = scheduler.nightly();

        assertThat(next.pruned().pruned()).containsExactly(repo.sha("m1"));
        assertThat(next.pruned().keep()).contains(repo.sha("m2"), repo.sha("m3"), repo.sha("m4"));
    }

    private void failed(CommitSha commit) {
        long id = store.begin(commit, clock.instant());
        store.failed(id, "javac ran out of memory", clock.instant());
        clock.advance(Duration.ofSeconds(1));
    }

    @Test
    void whenGitFailsTheNightlySkipsMasterAndKeepsTheTipsItRecorded() {
        scheduler.nightly();
        ready(repo.sha("m2"));
        indexJobsSucceeded();
        gitFails.set(true);

        IndexScheduler.Nightly nightly = scheduler.nightly();

        assertThat(nightly.enqueued()).isEmpty();
        assertThat(nightly.pruned().pruned()).isEmpty();
        assertThat(store.commits()).containsExactly(repo.sha("m2"));
    }

    @Test
    void theSqliteTipsOutliveTheirInstanceAndSkipARepeat() {
        try (TestDatabase workflowsDb = TestDatabase.create(WorkflowsModule.SCHEMA)) {
            MasterTips tips = MasterTips.sqlite(workflowsDb.dataSource());
            tips.record(repo.sha("m1"));
            tips.record(repo.sha("m2"));
            tips.record(repo.sha("m2"));
            tips.record(repo.sha("m3"));

            assertThat(MasterTips.sqlite(workflowsDb.dataSource()).latest(2))
                    .containsExactly(repo.sha("m3"), repo.sha("m2"));
            assertThat(tips.latest(5)).containsExactly(repo.sha("m3"), repo.sha("m2"), repo.sha("m1"));
        }
    }

    private void ready(CommitSha commit) {
        long id = store.begin(commit, clock.instant());
        store.ready(
                id,
                new IndexStore.Completion(1, 0, 1.0, 0, Map.of(), List.of(), 0, Optional.empty(), OptionalLong.empty()),
                clock.instant());
        clock.advance(Duration.ofSeconds(1));
    }

    /** The index jobs enqueued so far ran: a live index job keeps its commit whatever else does. */
    private void indexJobsSucceeded() {
        jobsDb.jdbc()
                .sql("UPDATE job SET status = 'SUCCEEDED' WHERE type = 'INDEX'")
                .update();
    }

    private void snapshot(int pr, CommitSha mergeBase) {
        PrNumber number = PrNumber.of(pr);
        PrContext context = new PrContext(
                number, "t", "a", "", "MERGED", "master", mergeBase, List.of(), List.of(), List.of(), List.of());
        snapshots.save(new PrSnapshot(
                number,
                "t",
                "a",
                "https://example/pull/" + pr,
                "master",
                repo.sha("m4"),
                mergeBase,
                mergeBase,
                clock.instant(),
                context));
    }

    /** The repository, with master at {@link #tip}, and every call failing while {@link #gitFails} is set. */
    private GitObjects movingMaster() {
        InvocationHandler handler = (proxy, method, args) -> {
            if (gitFails.get()) {
                throw new InfrastructureException("git timed out");
            }
            if (method.getName().equals("resolve") && IndexPruner.MASTER.equals(args[0])) {
                return Optional.of(tip.get());
            }
            try {
                return method.invoke(repo, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (GitObjects)
                Proxy.newProxyInstance(GitObjects.class.getClassLoader(), new Class<?>[] {GitObjects.class}, handler);
    }
}
