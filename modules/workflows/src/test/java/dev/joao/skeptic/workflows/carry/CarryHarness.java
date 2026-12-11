package dev.joao.skeptic.workflows.carry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryRebaseVerdicts;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * PR 101 of {@code make-repo.sh} after a first review: the review file of fake-claude's {@code success} scenario (one
 * finding, 101-W1 on {@code scripts/build.sh:3}) promoted in the reviews directory and merged with anchors at its head,
 * then a sync of a new head with a {@code REBASE_ONLY} verdict against it. The real pending edits, exporter, promoter
 * and merger run over it, linted by {@link DocumentedRulesLint} unless a test swaps the lint.
 */
final class CarryHarness implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha REBASED = CommitSha.of("4f8b569e6a78e428133e7df8104d73f2fe2499b5");
    static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    static final String REVIEW_NAME = "NO-ISSUE_pr_101_review.md";

    private static @Nullable Path fixtureRepo;

    final Path temp;
    final Path repo;
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T10:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock);
    final TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA, FindingsModule.SCHEMA);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final InMemoryRebaseVerdicts verdicts = new InMemoryRebaseVerdicts();
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final ProcessRunner processes = ProcessRunners.jdk();
    final GitObjects git;
    final DiffSource diffs;
    final FindingMerger merger;
    final PendingEdits edits;
    final Exporter exporter;
    final Path reviewsDir;
    final DocumentedRulesLint rules = new DocumentedRulesLint();

    /** The lint the exporter and the handler run, read at each call. */
    volatile ExportLint lint = rules;
    /** The linter probe the handler asks, read at each call. */
    volatile LinterProbe probe = LinterProbe.accepting();
    /** The promoter the handler promotes with, read at each call. */
    volatile Promoter promoter = FindingsModule.promoter();
    /** The merger the handler re-maps with, read at each call. */
    volatile FindingMerger remapper;

    /** Over the shared fixture repository, synced at {@link #REBASED}. */
    CarryHarness(Path temp) throws IOException {
        this(temp, fixtureRepo());
    }

    /** Over {@code repo}, a clone of the fixture repository, synced at {@link #REBASED}. */
    CarryHarness(Path temp, Path repo) throws IOException {
        this.temp = temp;
        this.repo = repo;
        GitModule module = new GitModule(processes);
        this.git = module.objects(repo);
        this.diffs = module.diffs(repo, git);
        this.merger = FindingsModule.merger(db.dataSource(), ids, AnchorService.create(git, diffs, module.lines(repo)));
        this.remapper = merger;
        this.edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, clock);
        this.exporter = FindingsModule.exporter(
                db.dataSource(), edits, (file, pr, version, previous) -> lint.lint(file, pr, version, previous), clock);
        this.reviewsDir = Files.createDirectories(temp.resolve("pr-analysis"));
        Files.copy(scenarioReview(), target());
        var view =
                ReviewFileParser.create().parse(target()).file().orElseThrow().buildView();
        merger.mergeAndPersist(PR, view, JobId.of(ids.next()));
        syncedAt(REBASED, RebaseResult.REBASE_ONLY);
    }

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }

    /** {@code make-repo.sh}, once per test JVM. Tests only read it and clone it with {@code --shared}. */
    static synchronized Path fixtureRepo() throws IOException {
        Path existing = fixtureRepo;
        if (existing != null) {
            return existing;
        }
        String base = System.getProperty("skeptic.test-data", System.getProperty("java.io.tmpdir"));
        Path target = Path.of(base, "carry-repo-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
        Files.createDirectories(target.getParent());
        ProcessResult result = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                repoRoot().resolve("fixtures/git/make-repo.sh").toString(),
                                target.toString())
                        .timeout(Duration.ofMinutes(2))
                        .build());
        assertThat(result.succeeded()).as(result.stderrText()).isTrue();
        fixtureRepo = target;
        return target;
    }

    /**
     * A clone of the fixture repository at {@code clone} with one commit on top of PR 101's head that writes
     * {@code scripts/build.sh} as {@code content}. Returns the clone and the commit.
     */
    static Map.Entry<Path, CommitSha> cloneWithBuildScript(Path clone, String content) throws IOException {
        ProcessRunner runner = ProcessRunners.jdk();
        exec(
                runner,
                clone.getParent(),
                "git",
                "clone",
                "-q",
                "--shared",
                fixtureRepo().toString(),
                clone.toString());
        exec(runner, clone, "git", "checkout", "-q", HEAD.hex());
        Files.writeString(clone.resolve("scripts/build.sh"), content);
        exec(
                runner,
                clone,
                "git",
                "-c",
                "user.name=Test",
                "-c",
                "user.email=test@example.com",
                "commit",
                "-q",
                "-am",
                "Same change, other lines");
        return Map.entry(
                clone,
                CommitSha.of(exec(runner, clone, "git", "rev-parse", "HEAD").strip()));
    }

    static String buildScriptAt(CommitSha commit) throws IOException {
        return exec(ProcessRunners.jdk(), fixtureRepo(), "git", "show", commit.hex() + ":scripts/build.sh");
    }

    private static String exec(ProcessRunner runner, Path dir, String... command) {
        ProcessResult result = runner.run(ProcessSpec.of(List.of(command))
                .in(dir)
                .env(Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"))
                .timeout(Duration.ofSeconds(60))
                .build());
        assertThat(result.succeeded())
                .as("%s: %s", List.of(command), result.stderrText())
                .isTrue();
        return result.stdoutText();
    }

    static Path scenarioReview() {
        return repoRoot().resolve("fixtures/fake-claude/scenarios/success/review.md");
    }

    Path target() {
        return reviewsDir.resolve(REVIEW_NAME);
    }

    String fileText() {
        try {
            return Files.readString(target());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A sync of PR 101 at {@code head} with a verdict of {@code result} against the reviewed head. */
    void syncedAt(CommitSha head, RebaseResult result) {
        synced(head);
        verdicts.record(new RebaseRecord(PR, HEAD, head, result, clock.instant()));
    }

    /** A sync of PR 101 at {@code head}, with no verdict. */
    void synced(CommitSha head) {
        synced(head, MERGE_BASE);
    }

    /** A sync of PR 101 at {@code head} with {@code mergeBase}, with no verdict. */
    void synced(CommitSha head, CommitSha mergeBase) {
        clock.advance(Duration.ofMinutes(1));
        snapshots.save(new PrSnapshot(
                PR,
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                mergeBase,
                MERGE_BASE,
                clock.instant(),
                new PrContext(
                        PR,
                        "Add build script",
                        "test-author",
                        "",
                        "open",
                        "master",
                        mergeBase,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of())));
    }

    CarryForwardHandler handler() {
        return new CarryForwardHandler(
                reviewsDir,
                new CarryForwardHandler.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        pr -> jobs.values().stream()
                                .filter(j -> j.prNumber().equals(OptionalInt.of(pr.value())))
                                .toList(),
                        snapshots,
                        verdicts,
                        ResumableReviews.of(
                                ReviewRuns.sqlite(
                                        db.dataSource(),
                                        FindingsModule.store(db.dataSource(), git, diffs, ids)
                                                .query()),
                                id -> Optional.ofNullable(jobs.get(id))),
                        exporter,
                        edits,
                        (file, pr, version, previous) -> lint.lint(file, pr, version, previous),
                        () -> probe.humanPass(),
                        (staged, target, previous) -> promoter.promote(staged, target, previous),
                        new FindingMerger() {
                            @Override
                            public List<MergedFinding> mergeAndPersist(
                                    PrNumber pr, dev.joao.skeptic.reviewfile.ReviewFileView view, JobId job) {
                                return remapper.mergeAndPersist(pr, view, job);
                            }

                            @Override
                            public List<MergedFinding> mergeAndPersist(
                                    PrNumber pr,
                                    dev.joao.skeptic.reviewfile.ReviewFileView view,
                                    JobId job,
                                    dev.joao.skeptic.findings.events.Actor actor,
                                    dev.joao.skeptic.findings.events.EventOperation operation) {
                                // The handler's actor and operation reach the store (THR-4)
                                return remapper.mergeAndPersist(pr, view, job, actor, operation);
                            }
                        },
                        key -> FindingsModule.anchorStatuses(db.dataSource(), key),
                        CarryForwardHandler.commitTimes(processes, repo, System.getenv()),
                        events,
                        clock));
    }

    /** Runs a new carry forward job of PR 101 in a fresh context. */
    CarryOutcome carry() {
        return handler().carry(carryJob(), "{}", new CarryContext());
    }

    /** A carry forward job of PR 101, as the queue would have it. */
    JobId carryJob() {
        return job(JobType.CARRY_FORWARD, "{}", JobStatus.RUNNING, "");
    }

    JobId job(JobType type, String params, JobStatus status, String head) {
        JobId id = JobId.of(ids.next());
        jobs.put(
                id,
                new Job(
                        id,
                        type,
                        OptionalInt.of(PR.value()),
                        Optional.of(head),
                        params,
                        "hash",
                        status,
                        JobPriority.USER,
                        1,
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        OptionalInt.empty(),
                        OptionalInt.empty(),
                        OptionalInt.empty(),
                        clock.instant(),
                        Optional.of(clock.instant()),
                        Optional.empty(),
                        Optional.empty()));
        return id;
    }

    FindingKey key(String fileId) {
        return FindingKey.of(db.jdbc()
                .sql("SELECT key FROM finding WHERE pr_number = ? AND file_id = ?")
                .param(PR.value())
                .param(fileId)
                .query(String.class)
                .single());
    }

    /** The finding's anchors as {@code <commit> <path>:<start>-<end>}, in order. */
    List<String> anchors(String fileId) {
        return db.jdbc()
                .sql("""
                        SELECT commit_sha, path, line_start, line_end FROM finding_anchor
                        WHERE finding_key = ? ORDER BY position
                        """)
                .param(key(fileId).value())
                .query((rs, row) -> rs.getString(1) + " " + rs.getString(2) + ":" + rs.getInt(3) + "-" + rs.getInt(4))
                .list();
    }

    /** Closes the database and the git readers, so no {@code git cat-file} outlives the test. */
    @Override
    public void close() {
        try {
            if (git instanceof AutoCloseable readers) {
                readers.close();
            }
        } catch (Exception e) {
            throw new IllegalStateException("could not close the git readers", e);
        } finally {
            db.close();
        }
    }
}
