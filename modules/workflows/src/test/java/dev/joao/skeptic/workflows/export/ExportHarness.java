package dev.joao.skeptic.workflows.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.HumanFinding;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import dev.joao.skeptic.workflows.review.ReviewHandler;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSettings;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * PR 101 of {@code make-repo.sh} with the review file fake-claude's {@code success} scenario writes, promoted in the
 * reviews directory and merged into a SQLite findings store, as after a first review: one finding, 101-W1. The real
 * pending edits and exporter run over it, linted by {@link #lint} ({@link DocumentedRulesLint} unless a test swaps it).
 * The real review handler, with fake-claude through {@code fixtures/workflows/claude}, can review it again.
 */
final class ExportHarness implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    static final String REVIEW_NAME = "NO-ISSUE_pr_101_review.md";
    static final RepoPath BUILD_SH = RepoPath.of("scripts/build.sh");
    static final String MODEL = "claude-opus-5-5";

    private static @Nullable Path fixtureRepo;

    final Path temp;
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T10:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock);
    final TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA, FindingsModule.SCHEMA);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final InMemoryFactsStore facts = new InMemoryFactsStore();
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final ProcessRunner processes = ProcessRunners.jdk();
    final GitObjects git;
    final dev.joao.skeptic.core.git.DiffSource diffs;
    final FindingsModule.Store findings;
    final PendingEdits edits;
    final Path reviewsDir;
    final Path runBase;
    final Path replayDir;
    final DocumentedRulesLint rules = new DocumentedRulesLint();
    /** The lint the exporter runs, read at each call. */
    volatile ExportLint lint = rules;

    final Exporter exporter;
    /** The linter probe the handlers ask, read at each call (W-1). */
    volatile LinterProbe probe = LinterProbe.accepting();

    ExportHarness(Path temp) throws IOException {
        this.temp = temp;
        Path repo = fixtureRepo();
        GitModule module = new GitModule(processes);
        this.git = module.objects(repo);
        this.diffs = module.diffs(repo, git);
        this.findings = FindingsModule.store(db.dataSource(), git, diffs, ids);
        this.edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, clock);
        this.exporter = FindingsModule.exporter(
                db.dataSource(), edits, (file, pr, version, previous) -> lint.lint(file, pr, version, previous), clock);
        this.reviewsDir = Files.createDirectories(temp.resolve("pr-analysis"));
        this.runBase = Files.createDirectories(temp.resolve("runs"));
        this.replayDir = Files.createDirectories(temp.resolve("sync-run/control/replay"));
        Files.writeString(replayDir.resolve("gh.jsonl"), "");
        Files.createDirectories(temp.resolve("home"));
        Files.copy(scenarioReview(), target());
        var view =
                ReviewFileParser.create().parse(target()).file().orElseThrow().buildView();
        FindingsModule.merger(db.dataSource(), ids).mergeAndPersist(PR, view, JobId.of(ids.next()));
        synced();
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
        Path target = Path.of(base, "export-repo-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
        Files.createDirectories(target.getParent());
        var result = ProcessRunners.jdk()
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

    ExportSettings settings() {
        return ExportSettings.humanPass(reviewsDir);
    }

    ExportHandler handler() {
        return new ExportHandler(
                settings(),
                new ExportHandler.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        exporter,
                        edits,
                        events,
                        () -> probe.humanPass(),
                        ResumableReviews.of(reviewRuns(), id -> Optional.ofNullable(jobs.get(id)))));
    }

    /** A job row of {@code type} for {@code pr} with {@code params}, as the queue would have it. */
    JobId job(JobType type, OptionalInt pr, String params) {
        return job(type, pr, params, JobStatus.RUNNING);
    }

    JobId job(JobType type, OptionalInt pr, String params, JobStatus status) {
        return job(type, pr, params, status, type == JobType.REVIEW ? HEAD.hex() : "");
    }

    /** A review job of the PR pinned at {@code head}. */
    JobId reviewJobAt(CommitSha head) {
        return job(JobType.REVIEW, OptionalInt.of(PR.value()), "{}", JobStatus.RUNNING, head.hex());
    }

    private JobId job(JobType type, OptionalInt pr, String params, JobStatus status, String head) {
        JobId id = JobId.of(ids.next());
        jobs.put(
                id,
                new Job(
                        id,
                        type,
                        pr,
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

    JobId exportJob() {
        return job(JobType.EXPORT, OptionalInt.of(PR.value()), "{}");
    }

    JobId reviewJob() {
        return job(JobType.REVIEW, OptionalInt.of(PR.value()), "{}");
    }

    /**
     * A review of the PR that stopped {@code status} and left its run, as the review handler records one: a job row
     * with that status, a {@code review_run} row and its run directory.
     */
    JobId stoppedReview(JobStatus status) throws IOException {
        JobId job = job(JobType.REVIEW, OptionalInt.of(PR.value()), "{}", status);
        Path dir = Files.createDirectories(runBase.resolve(job.value()));
        db.jdbc()
                .sql("""
                        INSERT INTO review_run (job_id, pr, head_sha, merge_base, run_dir, status, started_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(job.value())
                .param(PR.value())
                .param(HEAD.hex())
                .param(MERGE_BASE.hex())
                .param(dir.toString())
                .param(status.name())
                .param(clock.instant().toString())
                .update();
        return job;
    }

    FindingKey key(String fileId) {
        return FindingKey.of(db.jdbc()
                .sql("SELECT key FROM finding WHERE pr_number = ? AND file_id = ?")
                .param(PR.value())
                .param(fileId)
                .query(String.class)
                .single());
    }

    /** The edit's state and the job that exported it, as {@code "EXPORTED <job>"} or {@code "PENDING -"}. */
    String state(PendingEdit edit) {
        return db.jdbc()
                .sql("SELECT state, exported_by_job FROM pending_edit WHERE id = ?")
                .param(edit.id().value())
                .query((rs, row) -> rs.getString(1) + " "
                        + Optional.ofNullable(rs.getString(2)).orElse("-"))
                .single();
    }

    static PendingEdit recorded(EditOutcome outcome) {
        if (outcome instanceof EditOutcome.Recorded recorded) {
            return recorded.edit();
        }
        throw new AssertionError("refused: " + outcome);
    }

    /**
     * Writes the review file as a re-review that fixed 101-W1 and removed it from the Findings section would leave
     * it, without merging it.
     */
    void closeW1InTheFile() throws IOException {
        String text = fileText();
        String findings = text.substring(text.indexOf("#### Warnings"), text.indexOf("## Not verified"));
        Files.writeString(
                target(),
                text.replace(findings, "")
                        .replace(
                                "## Review log\n",
                                "## Review log\n### 2026-01-11 - re-review @ `96c6d84` (skill 2026-09-09) - Approve\n\n"
                                        + "The script sets -e now.\n\n| ID | Disposition | Rationale |\n|---|---|---|\n"
                                        + "| 101-W1 | Fixed | `set -e` added |\n\n"));
    }

    /** Changes 101-W1 to a Blocker. */
    PendingEdit severityOfW1() {
        return recorded(edits.changeSeverity(key("101-W1"), Severity.BLOCKER, "joao"));
    }

    /**
     * Changes 101-W1 to a Blocker, exports it with a process that dies after the rename and before its store commits
     * (E-5), then undoes the edit: the file says Blocker, the store Warning, the attempt is {@code STAGED} and nothing
     * is pending (wave M3b review, N19-3).
     */
    JobId attemptLeftStagedWithNothingPending() {
        PendingEdit severity = severityOfW1();
        JobId crashed = exportJob();
        Exporter dies = FindingsModule.exporter(
                db.dataSource(),
                edits,
                (file, pr, version, previous) -> lint.lint(file, pr, version, previous),
                clock,
                (staged, target, previous) -> {
                    FindingsModule.promoter().promote(staged, target, previous);
                    throw new IllegalStateException("killed after the rename");
                });
        try {
            dies.export(new dev.joao.skeptic.findings.export.ExportRequest(
                    PR, target(), crashed, dev.joao.skeptic.reviewfile.edit.LogEntryKind.HUMAN_PASS));
            throw new AssertionError("the export did not die");
        } catch (IllegalStateException expected) {
            // As a killed process
        }
        assertThat(fileText()).contains("- **Severity:** Blocker");
        assertThat(recorded(edits.undo(severity.id(), "joao")).id()).isEqualTo(severity.id());
        assertThat(edits.pending(PR)).isEmpty();
        assertThat(attempt(crashed)).isEqualTo("STAGED");
        assertThat(severityOfW1InTheStore()).isEqualTo("WARNING");
        return crashed;
    }

    String attempt(JobId job) {
        return db.jdbc()
                .sql("SELECT state FROM export_attempt WHERE job_id = ?")
                .param(job.value())
                .query(String.class)
                .single();
    }

    String severityOfW1InTheStore() {
        return db.jdbc()
                .sql("SELECT current_severity FROM finding WHERE key = ?")
                .param(key("101-W1").value())
                .query(String.class)
                .single();
    }

    /** Adds a Suggestion on line 3 of {@code scripts/build.sh} at the head. */
    PendingEdit addSuggestion() {
        return recorded(edits.add(
                PR,
                new HumanFinding(
                        Severity.SUGGESTION,
                        Introduced.INTRODUCED,
                        new FindingText(
                                "Build output is not checked",
                                "`scripts/build.sh:3`",
                                "The script echoes and never checks what it built.",
                                Optional.of("A broken build looks like a good one."),
                                "Backend Correctness - check what a script produced"),
                        new HumanFinding.Location(HEAD, BUILD_SH, Side.HEAD, LineRange.of(3, 3))),
                "joao"));
    }

    /** A snapshot and a facts pack for PR 101 at its head, as a sync would leave. */
    private void synced() {
        PrContext context = new PrContext(
                PR,
                "Add build script",
                "test-author",
                "",
                "open",
                "master",
                MERGE_BASE,
                List.of(),
                List.of(),
                List.of(),
                List.of());
        snapshots.save(new PrSnapshot(
                PR,
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                HEAD,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                context));
        facts.save(new FactsPack(PR, HEAD, MERGE_BASE, clock.instant(), List.of()));
    }

    /** The real review handler over fake-claude's {@code success} scenario. */
    ReviewHandler reviewHandler() throws IOException {
        Path skill = repoRoot().resolve("fixtures/workflows/skill");
        ReviewSettings settings = new ReviewSettings(
                runBase,
                skill,
                reviewsDir,
                fixtureRepo(),
                "https://github.com/example/repo",
                "http://127.0.0.1:7779/mcp",
                MODEL,
                "high",
                Set.of(MODEL),
                ReviewSettings.DEFAULT_TYPE_BUDGET,
                Duration.ofHours(3),
                Set.of("core"),
                List.of("mcp__skeptic__plan", "mcp__skeptic__source", "mcp__skeptic__submit_finding"));
        ClaudeRunner runner = new ClaudeRunner(
                processes,
                clock,
                new ClaudeSettings(
                        repoRoot().resolve("fixtures/workflows/claude"),
                        temp.resolve("home"),
                        "test-project",
                        "global",
                        Map.of(
                                "FAKE_CLAUDE_SCENARIO",
                                repoRoot()
                                        .resolve("fixtures/fake-claude/scenarios/success")
                                        .toString())),
                Optional::empty,
                new RunnerOptions(
                        Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofMinutes(2), PriceTable.defaults()));
        Path root = repoRoot();
        try (InputStream schema = Files.newInputStream(root.resolve("contracts/claude-settings.schema.json"));
                InputStream tools = Files.newInputStream(root.resolve("contracts/mcp-tools.json"))) {
            return new ReviewHandler(
                    settings,
                    new ReviewHandler.Ports(
                            id -> Optional.ofNullable(jobs.get(id)),
                            snapshots,
                            facts,
                            git,
                            (pr, head) -> pr.equals(PR) ? Optional.of(replayDir) : Optional.empty(),
                            RunDirectories.builder(schema, tools, ""),
                            runner,
                            Optional::empty,
                            TokenIssuers.inMemory(),
                            new ReviewLint(skill, processes),
                            FindingsModule.merger(db.dataSource(), ids),
                            findings.query(),
                            findings.submissions(),
                            FindingsModule.promoter(),
                            events,
                            processes,
                            db.dataSource(),
                            clock));
        }
    }

    ReviewRuns reviewRuns() {
        return ReviewRuns.sqlite(db.dataSource(), findings.query());
    }

    /** The review wrapped by the export that runs first. */
    ExportBeforeReview exportBefore(dev.joao.skeptic.jobs.JobHandler review) {
        return new ExportBeforeReview(
                review,
                settings(),
                new ExportBeforeReview.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        reviewRuns(),
                        exporter,
                        edits,
                        events,
                        () -> probe.humanPass()));
    }

    Path previousOf(JobId reviewJob) {
        return runBase.resolve(reviewJob.value()).resolve("work/previous.md");
    }

    /** Closes the database and the git readers, so no {@code git cat-file} outlives the test (N20-7). */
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
