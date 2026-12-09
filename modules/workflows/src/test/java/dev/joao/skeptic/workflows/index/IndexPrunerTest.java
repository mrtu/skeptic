package dev.joao.skeptic.workflows.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The keep-set: open PRs, open reviews, finding anchors, live index jobs and master. Everything else is pruned. */
class IndexPrunerTest {
    private static final Instant NOW = TestIndexMains.NOW;

    private final MutableClock clock = new MutableClock(NOW);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(7));
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase jobsDb = TestDatabase.create(JobsModule.SCHEMA);
    private final IndexStore store = new IndexStore(indexDb.dataSource());
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final Findings findings = new Findings();
    private final JobQueue queue = JobsModule.queue(
            jobsDb.dataSource(), clock, ids, new RecordingJobEvents(clock), JobsModule.costLedger(jobsDb.dataSource()));
    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("m1", List.of(), Map.of("a.txt", "1"))
            .change("m2", "m1", Map.of("a.txt", "2"))
            .change("m3", "m2", Map.of("a.txt", "3"))
            .change("m4", "m3", Map.of("a.txt", "4"))
            .change("side", "m1", Map.of("b.txt", "x"))
            .ref(IndexPruner.MASTER, "m4")
            .build());
    private final IndexPruner pruner =
            new IndexPruner(new IndexPruner.Ports(snapshots, findings, () -> queue, git, indexDb.dataSource()));

    @AfterEach
    void tearDown() {
        queue.close();
        jobsDb.close();
        indexDb.close();
    }

    @Test
    void everySnapshotOfAnOpenPrAndItsAnchorsAreKeptAndAClosedPrsArePruned() {
        snapshot(1, "OPEN", sha('a'), sha('b'), 1);
        snapshot(1, "OPEN", sha('c'), sha('b'), 2);
        findings.anchor(1, sha('d'));
        snapshot(2, "open", sha('e'), sha('f'), 1);
        snapshot(2, "MERGED", sha('1'), sha('2'), 2);
        findings.anchor(2, sha('3'));
        snapshot(5, "CLOSED", sha('4'), sha('5'), 1);
        List<CommitSha> indexed = List.of(
                sha('a'), sha('b'), sha('c'), sha('d'), sha('1'), sha('2'), sha('3'), sha('4'), sha('5'), sha('e'),
                sha('f'));
        indexed.forEach(this::ready);

        IndexPruner.Pruned pruned = pruner.prune();

        assertThat(pruned.keep()).contains(sha('a'), sha('b'), sha('c'), sha('d'));
        assertThat(pruned.pruned())
                .containsExactly(sha('1'), sha('2'), sha('3'), sha('4'), sha('5'), sha('e'), sha('f'));
        assertThat(store.commits()).containsExactly(sha('a'), sha('b'), sha('c'), sha('d'));
    }

    @Test
    void anOpenReviewKeepsItsHeadMergeBaseAndAnchorsEvenOnAClosedPr() {
        snapshot(3, "OPEN", sha('a'), sha('b'), 1);
        snapshot(3, "CLOSED", sha('c'), sha('d'), 2);
        findings.anchor(3, sha('e'));
        job(JobType.REVIEW, JobStatus.INTERRUPTED, 3, sha('a'));
        job(JobType.REVIEW, JobStatus.SUCCEEDED, 3, sha('c'));
        List.of(sha('a'), sha('b'), sha('c'), sha('d'), sha('e')).forEach(this::ready);

        IndexPruner.Pruned pruned = pruner.prune();

        assertThat(pruned.pruned()).containsExactly(sha('c'), sha('d'));
        assertThat(store.commits()).containsExactly(sha('a'), sha('b'), sha('e'));
    }

    @Test
    void reviewsQueuedRunningOrOverBudgetAreOpenToo() {
        job(JobType.REVIEW, JobStatus.QUEUED, 3, sha('a'));
        job(JobType.REVIEW, JobStatus.RUNNING, 3, sha('b'));
        job(JobType.REVIEW, JobStatus.BUDGET_EXCEEDED, 3, sha('c'));
        job(JobType.REVIEW, JobStatus.CANCELLED, 3, sha('d'));
        job(JobType.REVIEW, JobStatus.NEEDS_ATTENTION, 3, sha('e'));

        assertThat(pruner.keepSet()).contains(sha('a'), sha('b'), sha('c')).doesNotContain(sha('d'), sha('e'));
    }

    @Test
    void theCommitsOfLiveIndexJobsAreKept() {
        job(JobType.INDEX, JobStatus.QUEUED, 0, sha('a'));
        job(JobType.INDEX, JobStatus.RUNNING, 0, sha('b'));
        job(JobType.INDEX, JobStatus.FAILED, 0, sha('c'));
        job(JobType.SYNC, JobStatus.RUNNING, 3, sha('d'));

        assertThat(pruner.keepSet()).contains(sha('a'), sha('b')).doesNotContain(sha('c'), sha('d'));
    }

    @Test
    void mastersTipAndTheLatestTwoTipsTheNightlyRecordedAreKept() {
        // Indexed in this order: the nightly of m1, of m2, a side branch, then m3. The tip m4 is not indexed yet
        List.of(git.sha("m1"), git.sha("m2"), git.sha("side"), git.sha("m3")).forEach(this::ready);
        List.of(git.sha("m1"), git.sha("m2"), git.sha("m3")).forEach(pruner::recordMasterTip);

        IndexPruner.Pruned pruned = pruner.prune();

        assertThat(pruned.keep()).containsExactlyInAnyOrder(git.sha("m4"), git.sha("m3"), git.sha("m2"));
        assertThat(pruned.pruned()).containsExactly(git.sha("m1"), git.sha("side"));
    }

    @Test
    void withoutMasterInTheCloneNothingIsKeptForIt() {
        InMemoryGit noMaster = InMemoryGit.of(
                RepoSpec.builder().commit("m1", List.of(), Map.of("a.txt", "1")).build());
        IndexPruner bare = new IndexPruner(
                new IndexPruner.Ports(snapshots, findings, () -> queue, noMaster, indexDb.dataSource()));
        ready(noMaster.sha("m1"));

        assertThat(bare.keepSet()).isEmpty();
        assertThat(bare.prune().pruned()).containsExactly(noMaster.sha("m1"));
    }

    @Test
    void anOpenPrKeepsTheCommitsOfItsLatestThreeSnapshotsOnly() {
        // Wave M3 review, WF4-4: every head of every snapshot was kept for as long as the PR stayed open
        snapshot(1, "OPEN", sha('a'), sha('f'), 1);
        snapshot(1, "OPEN", sha('b'), sha('f'), 2);
        snapshot(1, "OPEN", sha('c'), sha('f'), 3);
        snapshot(1, "OPEN", sha('d'), sha('f'), 4);
        snapshot(1, "OPEN", sha('e'), sha('f'), 5);

        assertThat(pruner.keepSet())
                .contains(sha('c'), sha('d'), sha('e'), sha('f'))
                .doesNotContain(sha('a'), sha('b'));
    }

    @Test
    void aPrNotSyncedForThirtyDaysOfOtherSyncsCountsAsClosed() {
        // Wave M3 review, WF4-4: a PR merged on GitHub and never synced again still read as open
        snapshot(1, "OPEN", sha('a'), sha('b'), 1);
        findings.anchor(1, sha('d'));
        snapshot(2, "OPEN", sha('c'), sha('e'), (int) Duration.ofDays(31).toMinutes());
        snapshot(3, "OPEN", sha('1'), sha('2'), (int) Duration.ofDays(29).toMinutes());

        assertThat(pruner.keepSet())
                .contains(sha('c'), sha('e'), sha('1'), sha('2'))
                .doesNotContain(sha('a'), sha('b'), sha('d'));
        assertThat(pruner.openPrs()).extracting(PrSnapshot::pr).containsExactly(PrNumber.of(2), PrNumber.of(3));
    }

    @Test
    void aReviewWithoutAHeadKeepsItsPrsLatestSnapshot() {
        // Wave M3 review, WF4-4: the review runs at the PR's latest snapshot, closed or not
        snapshot(3, "OPEN", sha('a'), sha('b'), 1);
        snapshot(3, "CLOSED", sha('c'), sha('d'), 2);
        JobId review = job(JobType.REVIEW, JobStatus.QUEUED, 3, sha('0'));
        jobsDb.jdbc()
                .sql("UPDATE job SET head_sha = NULL WHERE id = ?")
                .param(review.value())
                .update();

        assertThat(pruner.keepSet()).contains(sha('c'), sha('d')).doesNotContain(sha('a'), sha('b'));
    }

    @Test
    void aRunThatIsIndexingIsNeverPruned() {
        store.begin(sha('a'), NOW);
        ready(sha('b'));

        IndexPruner.Pruned pruned = pruner.prune();

        assertThat(pruned.pruned()).containsExactly(sha('b'));
        assertThat(store.report(sha('a')).orElseThrow().state()).isEqualTo(IndexStatus.State.INDEXING);
    }

    private void ready(CommitSha commit) {
        long id = store.begin(commit, clock.instant());
        store.ready(
                id,
                new IndexStore.Completion(1, 0, 1.0, 0, Map.of(), List.of(), 0, Optional.empty(), OptionalLong.empty()),
                clock.instant());
        clock.advance(Duration.ofSeconds(1));
    }

    private void snapshot(int pr, String state, CommitSha head, CommitSha mergeBase, int minute) {
        PrNumber number = PrNumber.of(pr);
        PrContext context = new PrContext(
                number, "t", "a", "", state, "master", mergeBase, List.of(), List.of(), List.of(), List.of());
        snapshots.save(new PrSnapshot(
                number,
                "t",
                "a",
                "https://example/pull/" + pr,
                "master",
                head,
                mergeBase,
                mergeBase,
                NOW.plus(Duration.ofMinutes(minute)),
                context));
    }

    private JobId job(JobType type, JobStatus status, int pr, CommitSha head) {
        JobId id = JobId.of(ids.next());
        jobsDb.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, ?, ?, ?, '{}', ?, ?, 1, ?)
                        """)
                .param(id.value())
                .param(type.name())
                .param(pr == 0 ? null : pr)
                .param(head.hex())
                .param(id.value())
                .param(status.name())
                .param(NOW.toString())
                .update();
        return id;
    }

    private static CommitSha sha(char c) {
        return CommitSha.of(String.valueOf(c).repeat(40));
    }

    /** Findings with one anchor each, the only part the pruner reads. */
    private static final class Findings implements FindingQuery {
        private final Map<PrNumber, List<FindingView>> byPr = new HashMap<>();
        private int next;

        void anchor(int pr, CommitSha commit) {
            PrNumber number = PrNumber.of(pr);
            next++;
            Anchor anchor = new Anchor(
                    commit,
                    RepoPath.of("a.txt"),
                    Side.HEAD,
                    LineRange.of(1, 1),
                    "0".repeat(64),
                    AnchorRole.PRIMARY,
                    false);
            byPr.computeIfAbsent(number, n -> new ArrayList<>())
                    .add(new FindingView(
                            new FindingKey("01JDXNDEXF000000000000000" + next),
                            number,
                            Optional.empty(),
                            Severity.WARNING,
                            "t",
                            Introduced.INTRODUCED,
                            FindingOrigin.SUBMISSION,
                            FindingStatus.OPEN,
                            List.of(anchor),
                            List.of()));
        }

        @Override
        public List<FindingView> findings(PrNumber pr) {
            return byPr.getOrDefault(pr, List.of());
        }

        @Override
        public Optional<FindingView> finding(FindingKey key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<FindingSubmission> submissions(JobId job) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
            throw new UnsupportedOperationException();
        }
    }
}
