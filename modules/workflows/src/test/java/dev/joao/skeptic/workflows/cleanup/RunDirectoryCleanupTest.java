package dev.joao.skeptic.workflows.cleanup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The 30-day expiry of run directories (DESIGN §5.5): an expired run nothing uses is deleted, and a run that a job,
 * a finding anchor or a snapshot still uses is kept.
 */
class RunDirectoryCleanupTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final CommitSha OLD_HEAD = CommitSha.of("1".repeat(40));
    private static final CommitSha NEW_HEAD = CommitSha.of("2".repeat(40));
    private static final CommitSha BASE = CommitSha.of("3".repeat(40));
    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    private static final Instant LONG_AGO = NOW.minus(Duration.ofDays(31));

    @TempDir
    Path temp;

    private final MutableClock clock = new MutableClock(NOW);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(11));
    private final TestDatabase db =
            TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA, FindingsModule.SCHEMA);
    private final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    private final InMemoryGit git = InMemoryGit.of(
            RepoSpec.builder().commit("base", List.of(), Map.of("a.txt", "a\n")).build());
    private final FindingsModule.Store findings = FindingsModule.store(db.dataSource(), git, git, ids);
    private final ReviewRunRepository runs = new ReviewRunRepository(db.dataSource(), findings.query());
    private JobQueue queue;
    private Path base;
    private RunDirectoryCleanup cleanup;

    @BeforeEach
    void setUp() throws Exception {
        base = Files.createDirectories(temp.resolve("runs"));
        queue = JobsModule.queue(
                db.dataSource(),
                clock,
                ids,
                JobsModule.events(db.dataSource(), clock),
                JobsModule.costLedger(db.dataSource()));
        cleanup = new RunDirectoryCleanup(
                new RunDirectoryCleanup.Ports(base, () -> queue, snapshots, findings.query(), db.dataSource(), clock));
    }

    @AfterEach
    void tearDown() {
        queue.close();
        db.close();
    }

    @Test
    void anExpiredRunNothingUsesIsDeletedAndARecentOneIsKept() throws Exception {
        Path expired = run(job(JobType.REVIEW, JobStatus.SUCCEEDED, OLD_HEAD, LONG_AGO));
        Path recent = run(job(JobType.REVIEW, JobStatus.FAILED, OLD_HEAD, NOW.minus(Duration.ofDays(29))));

        RunDirectoryCleanup.Swept swept = cleanup.sweep();

        assertThat(swept.deleted()).containsExactly(expired);
        assertThat(expired).doesNotExist();
        assertThat(recent.resolve("repo/file")).exists();
        assertThat(swept.kept()).containsExactly(recent);
    }

    @Test
    void deletingTheRunOfAResumableReviewDiscardsItsDrafts() throws Exception {
        // Without its run directory the review can't be resumed, so its live drafts would stay for good (F11-1)
        RunDirectoryCleanup withDrafts = new RunDirectoryCleanup(new RunDirectoryCleanup.Ports(
                base,
                () -> queue,
                snapshots,
                findings.query(),
                db.dataSource(),
                clock,
                Optional.of(findings.submissions())));
        JobId interrupted = job(JobType.REVIEW, JobStatus.INTERRUPTED, OLD_HEAD, LONG_AGO);
        JobId overBudget = job(JobType.REVIEW, JobStatus.BUDGET_EXCEEDED, OLD_HEAD, LONG_AGO);
        JobId recent = job(JobType.REVIEW, JobStatus.INTERRUPTED, OLD_HEAD, NOW.minus(Duration.ofDays(1)));
        JobId succeeded = job(JobType.REVIEW, JobStatus.SUCCEEDED, NEW_HEAD, LONG_AGO);
        for (JobId job : List.of(interrupted, overBudget, recent, succeeded)) {
            run(job);
        }
        String interruptedDraft = draft(interrupted, 1);
        String overBudgetDraft = draft(overBudget, 2);
        String recentDraft = draft(recent, 3);
        String succeededRow = draft(succeeded, 4);

        assertThat(withDrafts.sweep().deleted()).hasSize(3);

        assertThat(findingKeys()).doesNotContain(interruptedDraft, overBudgetDraft);
        // A run that can still be resumed keeps its drafts. A job that ended for good was discarded when it ended
        assertThat(findingKeys()).contains(recentDraft, succeededRow);
    }

    @Test
    void withoutASinkTheCleanupDeletesAndDiscardsNothing() throws Exception {
        JobId interrupted = job(JobType.REVIEW, JobStatus.INTERRUPTED, OLD_HEAD, LONG_AGO);
        Path dir = run(interrupted);
        String draft = draft(interrupted, 1);

        assertThat(cleanup.sweep().deleted()).containsExactly(dir);

        assertThat(findingKeys()).contains(draft);
    }

    @Test
    void aRunWhoseJobIsQueuedOrRunningIsKeptWhateverItsAge() throws Exception {
        Path queued = run(job(JobType.REVIEW, JobStatus.QUEUED, OLD_HEAD, LONG_AGO));
        Path running = run(job(JobType.SYNC, JobStatus.RUNNING, OLD_HEAD, LONG_AGO));

        assertThat(cleanup.sweep().deleted()).isEmpty();

        assertThat(queued).exists();
        assertThat(running).exists();
    }

    @Test
    void aReviewWhosePromotedFileIsNotMergedYetIsKept() throws Exception {
        JobId job = job(JobType.REVIEW, JobStatus.NEEDS_ATTENTION, OLD_HEAD, LONG_AGO);
        Path dir = run(job);
        review(job, dir);
        runs.recordPromotion(job, temp.resolve("review.md"), "a".repeat(64));

        assertThat(cleanup.sweep().deleted()).isEmpty();
        assertThat(dir).exists();

        runs.recordMerged(job, NOW);
        assertThat(cleanup.sweep().deleted()).containsExactly(dir);
    }

    @Test
    void aReviewWhoseHeadIsStillAFindingAnchorIsKept() throws Exception {
        JobId anchored = job(JobType.REVIEW, JobStatus.SUCCEEDED, OLD_HEAD, LONG_AGO);
        Path anchoredDir = run(anchored);
        review(anchored, anchoredDir);
        JobId unanchored = job(JobType.REVIEW, JobStatus.SUCCEEDED, NEW_HEAD, LONG_AGO);
        Path unanchoredDir = run(unanchored);
        review(unanchored, unanchoredDir);
        anchorAt(OLD_HEAD);

        assertThat(cleanup.sweep().deleted()).containsExactly(unanchoredDir);

        assertThat(anchoredDir).exists();
    }

    @Test
    void theSyncWhoseRecordingTheLatestSnapshotUsesIsKept() throws Exception {
        Path olderSync = sync(OLD_HEAD, LONG_AGO);
        Path latestSync = sync(NEW_HEAD, LONG_AGO);
        snapshot(OLD_HEAD, LONG_AGO);
        snapshot(NEW_HEAD, LONG_AGO.plusSeconds(1));

        assertThat(cleanup.sweep().deleted()).containsExactly(olderSync);

        assertThat(latestSync.resolve("control/replay/gh.jsonl")).exists();
    }

    @Test
    void theSyncAQueuedReviewNeedsIsKept() throws Exception {
        Path neededSync = sync(OLD_HEAD, LONG_AGO);
        snapshot(NEW_HEAD, LONG_AGO);
        Path queuedReview = run(job(JobType.REVIEW, JobStatus.QUEUED, OLD_HEAD, NOW));

        assertThat(cleanup.sweep().deleted()).isEmpty();

        assertThat(neededSync).exists();
        assertThat(queuedReview).exists();
    }

    @Test
    void directoriesThatAreNotRunsOfKnownJobsAreLeftAlone() throws Exception {
        Path notAJob = Files.createDirectories(base.resolve("preflight-something"));
        Path unknownJob = Files.createDirectories(base.resolve(ids.next()));
        Path file = Files.writeString(base.resolve(ids.next()), "not a directory");

        RunDirectoryCleanup.Swept swept = cleanup.sweep();

        assertThat(swept.deleted()).isEmpty();
        assertThat(notAJob).exists();
        assertThat(unknownJob).exists();
        assertThat(file).exists();
    }

    @Test
    void deletingARunNeverFollowsALink() throws Exception {
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Path precious = Files.writeString(outside.resolve("precious.txt"), "keep me");
        JobId expired = job(JobType.REVIEW, JobStatus.SUCCEEDED, OLD_HEAD, LONG_AGO);
        Path dir = run(expired);
        Files.createSymbolicLink(dir.resolve("work-link"), outside);
        // A link in the base directory named like an expired job's run is not a run directory
        JobId linked = job(JobType.REVIEW, JobStatus.SUCCEEDED, OLD_HEAD, LONG_AGO);
        Path link = Files.createSymbolicLink(base.resolve(linked.value()), outside);

        assertThat(cleanup.sweep().deleted()).containsExactly(dir);

        assertThat(precious).hasContent("keep me");
        assertThat(link).isSymbolicLink();
    }

    @Test
    void theExpiryMustBePositiveAndAMissingBaseIsNothingToDo() throws Exception {
        var ports = new RunDirectoryCleanup.Ports(
                temp.resolve("absent"), () -> queue, snapshots, findings.query(), db.dataSource(), clock);
        assertThat(new RunDirectoryCleanup(ports).sweep().deleted()).isEmpty();
        assertThatThrownBy(() -> new RunDirectoryCleanup(ports, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(RunDirectoryCleanup.DEFAULT_EXPIRY).isEqualTo(Duration.ofDays(30));
    }

    private JobId job(JobType type, JobStatus status, CommitSha head, Instant ended) {
        JobId id = JobId.of(ids.next());
        boolean live = status == JobStatus.QUEUED || status == JobStatus.RUNNING;
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at, started_at, finished_at)
                        VALUES (?, ?, ?, ?, '{}', ?, ?, 1, ?, ?, ?)
                        """)
                .param(id.value())
                .param(type.name())
                .param(PR.value())
                .param(head.hex())
                .param(id.value())
                .param(status.name())
                .param(ended.minus(Duration.ofHours(1)).toString())
                .param(ended.minus(Duration.ofMinutes(30)).toString())
                .param(live ? null : ended.toString())
                .update();
        return id;
    }

    private Path run(JobId job) throws Exception {
        Path dir = Files.createDirectories(base.resolve(job.value()).resolve("repo"));
        Files.writeString(dir.resolve("file"), "x");
        return base.resolve(job.value());
    }

    private void review(JobId job, Path dir) {
        CommitSha head =
                CommitSha.of(queue.findById(job).orElseThrow().headSha().orElseThrow());
        runs.start(job, PR, head, BASE, dir, Optional.empty(), Optional.empty(), "m", "high", LONG_AGO);
    }

    /** A succeeded sync that pinned {@code head}, with its recording, as WF-1 leaves it. */
    private Path sync(CommitSha head, Instant ended) throws Exception {
        JobId job = job(JobType.SYNC, JobStatus.SUCCEEDED, CommitSha.of("0".repeat(40)), ended);
        db.jdbc()
                .sql(
                        "INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, 'refs', 'SUCCEEDED', ?)")
                .param(job.value())
                .param("{\"pr\":101,\"head\":\"" + head.hex() + "\",\"baseTip\":\"" + BASE.hex()
                        + "\",\"baseRef\":\"master\",\"stackParents\":[]}")
                .update();
        Path replay = Files.createDirectories(base.resolve(job.value()).resolve("control/replay"));
        Files.writeString(replay.resolve("gh.jsonl"), "");
        clock.advance(Duration.ofSeconds(1));
        return base.resolve(job.value());
    }

    private void snapshot(CommitSha head, Instant at) {
        PrContext context =
                new PrContext(PR, "t", "a", "", "open", "master", BASE, List.of(), List.of(), List.of(), List.of());
        snapshots.save(
                new PrSnapshot(PR, "t", "a", "https://example/pull/101", "master", head, BASE, BASE, at, context));
    }

    /** A live draft the sink wrote for one of the job's submissions, as {@code submitFinding} leaves it. */
    private String draft(JobId job, int n) {
        String key = ids.next();
        String fileId = "101-W" + n;
        History.seed(db.dataSource(), jdbc -> {
            jdbc.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin,
                                status)
                            VALUES (?, 101, ?, 'W', 'WARNING', 't', 'SUBMISSION', 'DRAFT')
                            """).param(key).param(fileId).update();
            jdbc.sql("""
                            INSERT INTO finding_submission (job_id, file_id, position, finding_key, submission_json)
                            VALUES (?, ?, 0, ?, '{}')
                            """).param(job.value()).param(fileId).param(key).update();
        });
        return key;
    }

    private List<String> findingKeys() {
        return db.jdbc().sql("SELECT key FROM finding").query(String.class).list();
    }

    private void anchorAt(CommitSha commit) {
        String key = ids.next();
        History.seed(db.dataSource(), jdbc -> {
            jdbc.sql("""
                            INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin,
                                status)
                            VALUES (?, 101, '101-W1', 'W', 'WARNING', 't', 'BOTH', 'OPEN')
                            """).param(key).update();
            jdbc.sql("""
                            INSERT INTO finding_anchor (finding_key, position, commit_sha, path, side, line_start,
                                line_end, quoted_sha256, role)
                            VALUES (?, 0, ?, 'a.txt', 'HEAD', 1, 1, ?, 'PRIMARY')
                            """).param(key).param(commit.hex()).param("a".repeat(64)).update();
        });
    }
}
