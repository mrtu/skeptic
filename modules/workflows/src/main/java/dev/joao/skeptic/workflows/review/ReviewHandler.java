package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.RunHandle;
import dev.joao.skeptic.ai.runner.RunLeftovers;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.analyse.facts.FactsSummaryRenderer;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.git.JobClone;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.workflows.internal.review.LogEntryEvents;
import dev.joao.skeptic.workflows.internal.review.PrLocks;
import dev.joao.skeptic.workflows.internal.review.ProgressListener;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles.ExistingReview;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import dev.joao.skeptic.workflows.internal.trace.TracePrices;
import dev.joao.skeptic.workflows.internal.trace.TraceSteps;
import dev.joao.skeptic.workflows.since.SinceLastReview;
import dev.joao.skeptic.workflows.since.SinceLastReviews;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/**
 * The {@code review} job (DESIGN §7). An AI job: never resumed automatically after a restart.
 *
 * <ol>
 *   <li><b>prepare:</b> reads the job's params (model, effort), needs a snapshot and facts for the pinned (PR, head),
 *       a sync recording, an open pre-flight gate and some budget under the PR cap. Under the per-PR lock it reads
 *       the review file (if any) as {@code previous.md}, issues an MCP token for the job's {@link ReviewScope},
 *       builds the run directory, clones the repo at the pinned refs and copies the replay data.
 *   <li><b>run:</b> {@code claude} through {@link ClaudeRunner} with budget {@code min(type default, remaining cap)}.
 *       The session id is stored as soon as {@code system/init} reports it.
 *   <li><b>head-check, lint, repair, parse, promote, merge</b> (DESIGN §7.7), on the runner's snapshot of the review
 *       file only, never on {@code work/review}. Lint reads a copy of the checked bytes in a directory only Skeptic
 *       writes. The findings store is changed only after the file was promoted.
 * </ol>
 *
 * <p>Every {@code claude} call gets its own MCP token, valid for {@link ReviewSettings#tokenValidity()}: the first
 * run, the one repair and each resume. All are revoked when the job stops, whatever the outcome. A
 * {@code BUDGET_EXCEEDED} or {@code INTERRUPTED} job handled again resumes its session in the same run directory,
 * with the model and effort it started with.
 */
public final class ReviewHandler implements JobHandler {
    /** The stages recorded for the UI. */
    public static final List<String> STAGES =
            List.of("prepare", "run", "head-check", "lint", "repair", "parse", "promote", "merge");

    static final String RESUME_PROMPT = "The run stopped when it reached its budget. Continue the review from where"
            + " you stopped and finish the review file.";

    static final String INTERRUPTED_PROMPT = "The run was interrupted when Skeptic stopped. Continue the review from"
            + " where you stopped and finish the review file.";

    /** The prompt of a resume after the Mac slept or the network dropped mid-call (JOB-2). */
    static final String DOWNTIME_PROMPT = "The run was interrupted when the computer slept or lost its network."
            + " Continue the review from where you stopped and finish the review file.";

    /** The most lint output a repair prompt carries: it is one argv element, and macOS limits those. */
    static final int REPAIR_LINT_LIMIT = 64 * 1024;

    private static final System.Logger log = System.getLogger(ReviewHandler.class.getName());
    private static final Duration POLL = Duration.ofMillis(100);
    /** How long an interrupted call may take to stop, so its cost and session are still recorded. */
    private static final Duration STOP_WAIT = Duration.ofSeconds(30);

    /**
     * What the handler reads and writes through.
     *
     * @param tokens the MCP token issuer the {@code /mcp} transport validates against
     * @param lint {@code review_lint.py} of the user's skill (never the copy)
     * @param findingQuery reads the findings each job submitted through MCP, for the merge
     * @param submissions the sink the MCP tools write to, whose live drafts a job that promotes nothing discards
     * @param dataSource {@code skeptic.db}, for the review tables
     */
    public record Ports(
            JobLookup jobs,
            PrSnapshots snapshots,
            FactsStore facts,
            GitObjects git,
            ReplaySource replays,
            RunDirectoryBuilder runDirectories,
            ClaudeRunner runner,
            PreflightGate gate,
            TokenIssuer tokens,
            ReviewLint lint,
            FindingMerger merger,
            FindingQuery findingQuery,
            SubmissionSink submissions,
            Promoter promoter,
            JobEvents events,
            ProcessRunner processes,
            DataSource dataSource,
            Clock clock) {}

    private final ReviewSettings settings;
    private final Ports ports;
    private final ReviewRunRepository runs;
    private final PrLocks locks = new PrLocks();
    private final ReviewFileParser parser = ReviewFileParser.create();

    private final Optional<SinceLastReviews> since;

    /** A handler whose re-reviews are not told what changed since the last review: tests that don't need it. */
    public ReviewHandler(ReviewSettings settings, Ports ports) {
        this(settings, ports, Optional.empty());
    }

    /**
     * A handler that tells each re-review what changed since the previous review (UX §3.4) in its addendum.
     *
     * @param since reads the commits, files and prior findings since the previous review file's head
     */
    public ReviewHandler(ReviewSettings settings, Ports ports, SinceLastReviews since) {
        this(settings, ports, Optional.of(since));
    }

    private ReviewHandler(ReviewSettings settings, Ports ports, Optional<SinceLastReviews> since) {
        this.settings = settings;
        this.ports = ports;
        this.since = since;
        this.runs = new ReviewRunRepository(ports.dataSource(), ports.findingQuery());
        this.sweep = root -> RunLeftovers.sweep(ports.processes(), root);
    }

    /**
     * Runs the review and ends the job with its outcome (DESIGN §5.2): returns on success, throws a
     * {@link JobOutcomeException} for {@code NEEDS_ATTENTION}, {@code ABORTED}, {@code BUDGET_EXCEEDED} and
     * {@code FAILED}. A cancelled or interrupted job returns too: the queue already holds that status, and keeps it.
     */
    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        handle(job, params, context, BeforeFirstRun.NONE);
    }

    /**
     * What runs once a new review's checks passed (snapshot, facts, pre-flight, skill version, recording, budget) and
     * before its run is recorded and its review file read: the export of DESIGN §7.8 step 2 (wave M2c review, F13-5).
     * A review that ends before this point wrote nothing, so a stopped review of the PR can still resume over the file
     * it read. Never called for a resume.
     */
    @FunctionalInterface
    public interface BeforeFirstRun {
        /** Nothing before the run. */
        BeforeFirstRun NONE = (job, pr, context) -> Before.goOn(Optional.empty());

        Before run(JobId job, PrNumber pr, JobContext context) throws IOException;
    }

    /**
     * What {@link BeforeFirstRun} decided.
     *
     * @param export how the export ended, or why it was skipped, for the review's outcome (F13-2). Empty when nothing
     *     was tried
     * @param ending the review's outcome when it must not run, such as an export that failed the lint
     */
    public record Before(Optional<String> export, Optional<ReviewOutcome> ending) {
        public static Before goOn(Optional<String> export) {
            return new Before(export, Optional.empty());
        }

        public static Before end(Optional<String> export, ReviewOutcome ending) {
            return new Before(export, Optional.of(ending));
        }
    }

    /** Sets the status of a job that ended, as {@code JobQueue::settle} does (wave 4 review, F9-3). */
    @FunctionalInterface
    public interface JobSettle {
        boolean settle(JobId job, JobStatus to, String reason);
    }

    /** {@link #handle(JobId, String, JobContext)} with {@code before} run ahead of a new review's run. */
    public void handle(JobId job, String params, JobContext context, BeforeFirstRun before) throws Exception {
        ReviewOutcome outcome = review(job, params, context, before);
        if (outcome.status() != JobStatus.CANCELLED && outcome.status() != JobStatus.INTERRUPTED) {
            // The review ended on its own, as its run row says: a shutdown that came after its last step must not
            // leave the job INTERRUPTED, whose resume could only end ALREADY_RAN (F9-2)
            context.outcomeReached();
        }
        if (outcome.status() == JobStatus.INTERRUPTED && JobOutcome.byDowntime(outcome.reasonText())) {
            // The Mac slept or the network dropped mid-call (JOB-2): the job ends INTERRUPTED with the reason, and
            // resumes
            throw new JobOutcomeException(JobOutcome.interrupted(outcome.reasonText()));
        }
        switch (outcome.status()) {
            case SUCCEEDED, CANCELLED, INTERRUPTED -> {
                // The queue records SUCCEEDED on return, and a cancel or a shutdown has already set the status
            }
            case NEEDS_ATTENTION, ABORTED, BUDGET_EXCEEDED, FAILED ->
                throw new JobOutcomeException(new JobOutcome(outcome.status(), outcome.reasonText()));
            case QUEUED, RUNNING -> throw new IllegalStateException("a review can't end " + outcome.status());
        }
    }

    @Override
    public boolean isDeterministic() {
        return false;
    }

    @Override
    public List<String> stages() {
        return STAGES;
    }

    /**
     * Start-up recovery, called once before the queue runs jobs: marks the review runs a previous process left
     * {@code RUNNING} as {@code INTERRUPTED}, so they can be resumed, then merges every promoted review file the
     * findings store never took ({@link #remergePromoted()}).
     *
     * @return how many runs were marked interrupted
     */
    public int markInterruptedRuns() {
        return markInterruptedRuns((job, to, reason) -> false);
    }

    /**
     * {@link #markInterruptedRuns()}, then settles the job row of each run the start-up decided (wave 4 review, F9-3):
     * {@code SUCCEEDED} for a run merged at start, {@code NEEDS_ATTENTION} for one whose promoted file was superseded.
     * The app passes {@code JobQueue::settle}.
     */
    public int markInterruptedRuns(JobSettle settle) {
        List<Path> roots = runs.runningRunDirectories();
        int marked = runs.markRunningInterrupted(
                "Skeptic stopped while the review ran. Resume the job to continue its session",
                ports.clock().instant());
        if (marked > 0) {
            log.log(System.Logger.Level.WARNING, marked + " review run(s) were left running and are now interrupted");
        }
        // N12-2 (F8-2): a process that escaped the run when the JVM died would survive the resume, being older than
        // the new claude. Nothing can resume these runs yet: the queue has not started
        for (Path root : roots) {
            try {
                int killed = sweep.sweep(root);
                if (killed > 0) {
                    log.log(System.Logger.Level.WARNING, killed + " process(es) left in " + root + " were killed");
                }
            } catch (RuntimeException e) {
                log.log(System.Logger.Level.WARNING, "Could not sweep " + root + " for processes it left", e);
            }
        }
        remergePromoted(settle);
        return marked;
    }

    /** Kills what a run left in its run root ({@link RunLeftovers#sweep}). A seam for tests. */
    @FunctionalInterface
    interface RunSweep {
        int sweep(Path runRoot);
    }

    private volatile RunSweep sweep;

    /** Replaces the start-up sweep of interrupted runs: tests count the run roots it is given. */
    void sweepWith(RunSweep sweep) {
        this.sweep = sweep;
    }

    /**
     * The job was cancelled while queued, a resume included, so this handler never ran for it (N12-1, F11-1): its
     * live drafts are discarded, as for a review that ends for good without promoting. A promoted file whose merge
     * failed keeps them for the re-merge at start.
     */
    @Override
    public void abandoned(JobId job) {
        if (runs.find(job).flatMap(ReviewRuns.ReviewRun::promotedPath).isPresent()) {
            return;
        }
        int discarded = ports.submissions().discardDrafts(job);
        if (discarded > 0) {
            log.log(
                    System.Logger.Level.INFO,
                    "Review " + job + " was cancelled before it ran again, " + discarded
                            + " live draft finding(s) discarded");
        }
    }

    /**
     * Merges each review file that was promoted but whose merge failed or never ran (F6-4), with the submissions of
     * its job. A file changed since its promotion is left alone: the store must describe what the run promoted, and
     * the user's edits come in through the review file import. A merge that fails again is tried at the next start.
     *
     * @return how many runs were merged
     */
    public int remergePromoted() {
        return remergePromoted((job, to, reason) -> false);
    }

    private int remergePromoted(JobSettle settle) {
        int merged = 0;
        for (JobId job : runs.promotedNotMerged()) {
            Optional<ReviewRuns.ReviewRun> run = runs.find(job);
            if (run.isEmpty() || run.get().promotedPath().isEmpty()) {
                continue;
            }
            Path path = run.get().promotedPath().get();
            try {
                Optional<String> onDisk = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        ? Optional.of(ReviewFiles.sha256(Files.readAllBytes(path)))
                        : Optional.empty();
                if (!onDisk.equals(run.get().promotedSha256())) {
                    if (onDisk.equals(run.get().previousSha256())) {
                        // F9-3: the promotion is recorded before the file is written, and the process stopped in
                        // between. The file is as the run read it, so the run can still resume and promote
                        runs.clearPromotion(job);
                        log.log(
                                System.Logger.Level.WARNING,
                                "Review " + job + " stopped before it promoted " + path + ", its run can resume");
                        continue;
                    }
                    String superseded =
                            path + " changed after this review promoted it, so its findings were not merged";
                    runs.recordSuperseded(job, superseded, ports.clock().instant());
                    settleJob(settle, job, JobStatus.NEEDS_ATTENTION, "PROMOTED_FILE_CHANGED: " + superseded);
                    log.log(
                            System.Logger.Level.WARNING,
                            path + " changed after review " + job + " promoted it, so its findings are not merged");
                    continue;
                }
                byte[] bytes = Files.readAllBytes(path);
                Optional<ReviewFileView> view = parser.parse(bytes).file().map(f -> f.buildView());
                if (view.isEmpty()) {
                    continue;
                }
                ports.merger()
                        .mergeAndPersist(run.get().pr(), view.get(), job, Actor.reviewJob(job), EventOperation.MERGED);
                runs.recordMerged(job, ports.clock().instant());
                runs.recordMergedAtStart(job, ports.clock().instant());
                ports.events().emit(job, "review-merged", path.toString());
                settleJob(
                        settle,
                        job,
                        JobStatus.SUCCEEDED,
                        "MERGED_AT_START: " + path + " was merged when Skeptic next started");
                merged++;
            } catch (IOException | RuntimeException e) {
                log.log(System.Logger.Level.ERROR, "Merging " + path + " of review " + job + " failed again", e);
            }
        }
        return merged;
    }

    /** Settles the job row as the start-up decided its run. A failure is logged: the run row says it all the same. */
    private static void settleJob(JobSettle settle, JobId job, JobStatus to, String reason) {
        try {
            if (!settle.settle(job, to, reason)) {
                log.log(System.Logger.Level.DEBUG, "The row of review " + job + " was not settled to " + to);
            }
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not settle the row of review " + job + " to " + to, e);
        }
    }

    /** Runs the job with the params of its row. */
    public ReviewOutcome review(JobId job, JobContext context) throws InterruptedException {
        return review(job, ports.jobs().find(job).map(Job::params).orElse(""), context);
    }

    /**
     * Runs the job, or resumes a {@code BUDGET_EXCEEDED} or {@code INTERRUPTED} one, and returns how it ended.
     *
     * @param params the job's params: {@code {"effort": ..., "model": ...}}, both optional
     */
    public ReviewOutcome review(JobId job, String params, JobContext context) throws InterruptedException {
        return review(job, params, context, BeforeFirstRun.NONE);
    }

    /** {@link #review(JobId, String, JobContext)} with {@code before} run ahead of a new review's run. */
    public ReviewOutcome review(JobId job, String params, JobContext context, BeforeFirstRun before)
            throws InterruptedException {
        ReviewOutcome outcome;
        List<String> export = new ArrayList<>(1);
        try {
            outcome = reviewOrResume(job, params, context, before, export);
        } catch (InterruptedException e) {
            ReviewOutcome interrupted = interrupted().withExport(export.stream().findFirst());
            finishIfStarted(job, interrupted);
            ports.events().emit(job, "review-outcome", interrupted.describe());
            throw e;
        } catch (IOException | RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Review " + job + " failed", e);
            outcome = ReviewOutcome.of(JobStatus.FAILED, "INTERNAL_ERROR", String.valueOf(e.getMessage()));
        }
        outcome = outcome.withExport(export.stream().findFirst());
        finishIfStarted(job, outcome);
        discardDraftsIfEnded(job, outcome);
        ports.events().emit(job, "review-outcome", outcome.describe());
        return outcome;
    }

    /**
     * A job that ends for good without promoting its review file leaves no live draft behind (F9-1): nothing it
     * submitted is in a promoted file. A budget-exceeded or interrupted job keeps them for its resume, and a promoted
     * file whose merge failed keeps them for the re-merge at start. The submissions themselves stay recorded.
     */
    private void discardDraftsIfEnded(JobId job, ReviewOutcome outcome) {
        if (outcome.status() == JobStatus.SUCCEEDED
                || outcome.status() == JobStatus.BUDGET_EXCEEDED
                || outcome.status() == JobStatus.INTERRUPTED) {
            return;
        }
        if (runs.find(job).flatMap(ReviewRuns.ReviewRun::promotedPath).isPresent()) {
            return;
        }
        try {
            int discarded = ports.submissions().discardDrafts(job);
            if (discarded > 0) {
                log.log(
                        System.Logger.Level.INFO,
                        "Review " + job + " ended " + outcome.status() + ", " + discarded
                                + " live draft finding(s) discarded");
            }
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not discard the live drafts of review " + job, e);
        }
    }

    /**
     * A new review took the place of the PR's stopped one, which is no longer its newest run and whose resume would
     * conflict with the file this review promotes: the stopped run's live drafts go (wave M2a review, F11-1, first
     * path). Its submissions stay recorded, should it be resumed after all.
     */
    private void supersede(JobId job, ReviewRuns.ReviewRun stopped) {
        try {
            int discarded = ports.submissions().discardDrafts(stopped.job());
            ports.events()
                    .emit(
                            job,
                            "review-superseded",
                            "review " + stopped.job().value() + " stopped " + stopped.status()
                                    + " and is replaced by this one, " + discarded
                                    + " live draft finding(s) of it discarded");
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not discard the live drafts of review " + stopped.job(), e);
        }
    }

    private void finishIfStarted(JobId job, ReviewOutcome outcome) {
        if (runs.find(job).filter(r -> r.status() == JobStatus.RUNNING).isPresent()) {
            runs.finish(job, outcome, ports.clock().instant());
        }
    }

    private ReviewOutcome reviewOrResume(
            JobId jobId, String params, JobContext context, BeforeFirstRun before, List<String> export)
            throws IOException, InterruptedException {
        Optional<Job> row = ports.jobs().find(jobId);
        if (row.isEmpty()) {
            return failed("JOB_NOT_FOUND", "no job " + jobId);
        }
        if (row.get().prNumber().isEmpty()) {
            return failed("NO_PR", "a review job needs a PR number");
        }
        PrNumber pr = PrNumber.of(row.get().prNumber().getAsInt());

        Optional<ReviewRuns.ReviewRun> prior = runs.find(jobId);
        if (prior.isPresent()) {
            JobStatus status = prior.get().status();
            if (status != JobStatus.BUDGET_EXCEEDED && status != JobStatus.INTERRUPTED) {
                return failed(
                        "ALREADY_RAN",
                        "this review job already ran and ended " + status
                                + ". Only a budget-exceeded or interrupted review resumes. Enqueue a new review");
            }
            return resume(jobId, context, prior.get());
        }

        ReviewParams choice;
        switch (ReviewParams.parse(params, settings)) {
            case ReviewParams.Parsed.Valid valid -> choice = valid.params();
            case ReviewParams.Parsed.Invalid invalid -> {
                return failed("INVALID_PARAMS", invalid.reason());
            }
        }

        Optional<CommitSha> pinned = row.get()
                .headSha()
                .filter(h -> !h.isBlank())
                .map(CommitSha::of)
                .or(() -> ports.snapshots().latest(pr).map(PrSnapshot::head));
        if (pinned.isEmpty()) {
            return failed("NO_SNAPSHOT", "PR " + pr.value() + " has not been synced. Run sync first");
        }
        CommitSha head = pinned.get();
        Optional<PrSnapshot> snapshot = ports.snapshots().at(pr, head);
        if (snapshot.isEmpty()) {
            return failed("NO_SNAPSHOT", "no snapshot of PR " + pr.value() + " at " + head.hex() + ". Run sync first");
        }
        Optional<FactsPack> facts = ports.facts().at(pr, head);
        if (facts.isEmpty()) {
            return failed("NO_FACTS", "no facts for PR " + pr.value() + " at " + head.hex() + ". Run sync first");
        }
        Optional<String> refusal = ports.gate().refusal();
        if (refusal.isPresent()) {
            return ReviewOutcome.of(JobStatus.ABORTED, "PREFLIGHT_NOT_PASSED", refusal.get());
        }
        Optional<LocalDate> skillVersion = skillVersion();
        if (skillVersion.isEmpty()) {
            return failed("SKILL_VERSION_UNKNOWN", "no 'Skill version: YYYY-MM-DD' in " + settings.skillDir());
        }
        Optional<Path> replay = ports.replays().replayDirectory(pr, head);
        if (replay.isEmpty()) {
            return failed(
                    "NO_RECORDING", "no sync recording of PR " + pr.value() + " at " + head.hex() + ". Run sync first");
        }
        // Before anything is built: with nothing left under the cap there is no session to resume, so the job
        // leaves no run behind and can simply be handled again once the cap allows (W7)
        Optional<BigDecimal> budget = budget(jobId, context);
        if (budget.isEmpty()) {
            return noBudget();
        }
        if (context.isCancelled()) {
            return stopped(context);
        }

        // Every check passed: only now may the export write the review file (F13-5)
        Before ahead = before.run(jobId, pr, context);
        ahead.export().ifPresent(export::add);
        if (ahead.ending().isPresent()) {
            return ahead.ending().get();
        }
        if (context.isCancelled()) {
            return stopped(context);
        }

        ReentrantLock lock = locks.of(pr);
        lockPr(jobId, pr, lock);
        try {
            return firstRun(
                    new Attempt(
                            jobId,
                            context,
                            pr,
                            snapshot.get().head(),
                            snapshot.get().mergeBase(),
                            choice),
                    snapshot.get(),
                    facts.get(),
                    skillVersion.get(),
                    replay.get(),
                    budget.get());
        } finally {
            lock.unlock();
        }
    }

    /** What every stage of one attempt needs. */
    private record Attempt(
            JobId job, JobContext context, PrNumber pr, CommitSha head, CommitSha mergeBase, ReviewParams choice) {}

    private void lockPr(JobId job, PrNumber pr, ReentrantLock lock) throws InterruptedException {
        if (!lock.tryLock()) {
            ports.events().emit(job, "waiting-for-pr-lock", "another review of PR " + pr.value() + " is running");
            lock.lockInterruptibly();
        }
    }

    private ReviewOutcome firstRun(
            Attempt attempt,
            PrSnapshot snapshot,
            FactsPack facts,
            LocalDate skillVersion,
            Path replay,
            BigDecimal budget)
            throws IOException, InterruptedException {
        JobId job = attempt.job();
        JobContext context = attempt.context();
        PrNumber pr = attempt.pr();
        stage(job, "prepare");
        Optional<ExistingReview> previous;
        try {
            previous = ReviewFiles.existing(settings.reviewsDir(), pr);
        } catch (ReviewFiles.AmbiguousReviewFile e) {
            return ReviewOutcome.of(JobStatus.NEEDS_ATTENTION, "AMBIGUOUS_REVIEW_FILE", String.valueOf(e.getMessage()));
        }
        Path runRoot = settings.runBaseDir().resolve(job.value());
        if (Files.exists(runRoot, LinkOption.NOFOLLOW_LINKS)) {
            return failed("RUN_DIRECTORY_EXISTS", "the run directory " + runRoot + " already exists");
        }
        Optional<ReviewRuns.ReviewRun> replaced = runs.latest(pr)
                .filter(r -> !r.job().equals(job))
                .filter(r -> r.status() == JobStatus.BUDGET_EXCEEDED || r.status() == JobStatus.INTERRUPTED);
        runs.start(
                job,
                pr,
                attempt.head(),
                attempt.mergeBase(),
                runRoot,
                previous.map(ExistingReview::name),
                previous.map(p -> ReviewFiles.sha256(p.bytes())),
                attempt.choice().model(),
                attempt.choice().effort(),
                ports.clock().instant());
        replaced.ifPresent(stopped -> supersede(job, stopped));

        ReviewScope scope = new ReviewScope(job, pr, attempt.mergeBase(), attempt.head(), findingIds(previous));
        try (JobToken token = new JobToken(scope)) {
            RunSpec spec = new RunSpec(
                    pr,
                    attempt.head(),
                    attempt.mergeBase(),
                    runRoot,
                    settings.skillDir(),
                    settings.mcpUrl(),
                    token.value(),
                    settings.featureKeys(),
                    new FactsSummaryRenderer().render(facts),
                    attempt.choice().effort(),
                    // The user's text reaches the agent here only: the prompt stays /code-review <N> (UX §3.5)
                    attempt.choice().context(),
                    sinceLastReview(job, pr, previous, attempt));
            RunDirectoryResult built = ports.runDirectories().build(spec, ports.git(), ports.clock());
            if (built instanceof RunDirectoryResult.Invalid invalid) {
                return failed(
                        "RUN_DIRECTORY_INVALID",
                        "the run directory is invalid, claude was not started: "
                                + String.join("; ", invalid.reasons()));
            }
            RunDirectory directory = ((RunDirectoryResult.Valid) built).directory();
            runs.recordSkillHash(job, directory.skillSha256());
            if (previous.isPresent()) {
                byte[] bytes = previous.get().bytes();
                Files.write(directory.work().resolve("previous.md"), bytes);
                // The copy a resume reads lives where the agent can't write
                Files.write(previousCopy(directory), bytes);
                Files.write(directory.reviewsDir().resolve(previous.get().name()), bytes);
            }
            new JobClone(ports.processes(), directory.repo(), settings.mainClone(), settings.githubUrl())
                    .create(pr, snapshot.baseRef(), attempt.head(), snapshot.baseTip());
            ReviewFiles.copyTree(replay, directory.control().resolve("replay"));
            context.setModel(attempt.choice().model(), attempt.choice().effort());
            context.setCliInfo(cliVersion(), directory.skillSha256());
            context.completeStage("prepare");
            if (context.isCancelled()) {
                return stopped(context);
            }

            RunRequest request = RunRequest.review(
                    directory,
                    pr,
                    attempt.choice().model(),
                    attempt.choice().effort(),
                    budget,
                    expectations(skillVersion));
            return runAndReconcile(attempt, token, directory, previous, skillVersion, "review", request);
        }
    }

    /**
     * What changed since the review file the run reads as {@code previous.md} (UX §3.4), for the addendum, with a
     * {@code since-last-review} event saying how much. Empty on a first review, for a file naming no full head, and
     * when it can't be read: the review runs without the section rather than not at all.
     */
    private Optional<RunSpec.Since> sinceLastReview(
            JobId job, PrNumber pr, Optional<ExistingReview> previous, Attempt attempt) {
        if (since.isEmpty() || previous.isEmpty()) {
            return Optional.empty();
        }
        Optional<SinceLastReviews.Previous> reviewed =
                SinceLastReviews.previous(previous.get().bytes());
        if (reviewed.isEmpty()) {
            ports.events().emit(job, "since-last-review", "the previous review file names no full Reviewed at head");
            return Optional.empty();
        }
        try {
            SinceLastReview changes = since.get().between(pr, reviewed.get(), attempt.head(), attempt.mergeBase());
            ports.events()
                    .emit(
                            job,
                            "since-last-review",
                            "from " + changes.from().hex() + " to "
                                    + changes.to().hex() + ": "
                                    + changes.commits().size() + " commit(s), "
                                    + changes.files().size()
                                    + " file(s), " + changes.findings().size() + " prior finding(s)"
                                    + listed("commits", changes.commitsListed())
                                    + listed("files", changes.filesListed()));
            return Optional.of(changes.toRunSpec());
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "Could not read what changed since the last review of " + job, e);
            ports.events().emit(job, "since-last-review", "could not be read: " + e.getMessage());
            return Optional.empty();
        }
    }

    private static String listed(String what, SinceLastReview.Listed listed) {
        return switch (listed) {
            case COMPLETE -> "";
            case CUT -> ", " + what + " cut at the limit";
            case UNREAD -> ", " + what + " not read: git could not list them";
        };
    }

    private ReviewOutcome resume(JobId job, JobContext context, ReviewRuns.ReviewRun prior)
            throws IOException, InterruptedException {
        Optional<String> session = prior.sessionId();
        if (session.isEmpty()) {
            return failed("NO_SESSION", "the " + prior.status() + " run has no session to resume");
        }
        // F13-5: the session read the review file as it was. Changed on disk since (another review's export, the
        // user), the resume would spend the rest of the budget and end PROMOTION_CONFLICT. The run ends FAILED here,
        // before claude starts, so it is not offered for a resume again
        Optional<String> changed = reviewFileChanged(prior);
        if (changed.isPresent()) {
            runs.markRunning(job);
            return failed("REVIEW_FILE_CHANGED", changed.get());
        }
        Optional<String> refusal = ports.gate().refusal();
        if (refusal.isPresent()) {
            return ReviewOutcome.of(JobStatus.ABORTED, "PREFLIGHT_NOT_PASSED", refusal.get());
        }
        Optional<LocalDate> skillVersion = skillVersion();
        if (skillVersion.isEmpty()) {
            return failed("SKILL_VERSION_UNKNOWN", "no 'Skill version: YYYY-MM-DD' in " + settings.skillDir());
        }
        Optional<BigDecimal> budget = budget(job, context);
        if (budget.isEmpty()) {
            return noBudget();
        }
        String prompt = prior.status() != JobStatus.INTERRUPTED
                ? RESUME_PROMPT
                : prior.reasonCode().filter(JobOutcome::byDowntime).isPresent() ? DOWNTIME_PROMPT : INTERRUPTED_PROMPT;
        // What the run started with, so a resume can't switch model or effort mid-session
        ReviewParams choice = new ReviewParams(
                prior.model().orElse(settings.model()), prior.effort().orElse(settings.effort()));
        PrNumber pr = prior.pr();
        ReentrantLock lock = locks.of(pr);
        lockPr(job, pr, lock);
        try {
            runs.markRunning(job);
            if (!Files.isDirectory(prior.runDirectory(), LinkOption.NOFOLLOW_LINKS)) {
                // The daily cleanup deletes an ended job's directory after 30 days, its session with it (F9-5).
                // The run ends FAILED, so it is not offered for a resume again
                return failed(
                        "RUN_DIRECTORY_GONE",
                        "the run directory " + prior.runDirectory()
                                + " is gone, with the session it would resume. Enqueue a new review");
            }
            RunDirectory directory = directory(prior);
            Optional<ExistingReview> previous = Optional.empty();
            if (prior.previousSha256().isPresent()) {
                byte[] bytes = Files.readAllBytes(previousCopy(directory));
                if (!ReviewFiles.sha256(bytes).equals(prior.previousSha256().get())) {
                    return failed("PREVIOUS_CHANGED", "the run's copy of the previous review file changed");
                }
                String name = prior.reviewName().orElseThrow();
                previous = Optional.of(new ExistingReview(name, bytes));
            }
            context.setModel(choice.model(), choice.effort());
            ReviewScope scope = new ReviewScope(job, pr, prior.mergeBase(), prior.head(), findingIds(previous));
            try (JobToken token = new JobToken(scope)) {
                token.write(directory.mcpConfigFile());
                RunRequest request = RunRequest.resume(
                        directory,
                        session.get(),
                        prompt,
                        choice.model(),
                        choice.effort(),
                        budget.get(),
                        expectations(skillVersion.get()),
                        prior.sessionCostUsd());
                return runAndReconcile(
                        new Attempt(job, context, pr, prior.head(), prior.mergeBase(), choice),
                        token,
                        directory,
                        previous,
                        skillVersion.get(),
                        "resume",
                        request);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Why the PR's review file on disk is not the one the run read, if it is not. */
    private Optional<String> reviewFileChanged(ReviewRuns.ReviewRun prior) throws IOException {
        Optional<ExistingReview> now;
        try {
            now = ReviewFiles.existing(settings.reviewsDir(), prior.pr());
        } catch (ReviewFiles.AmbiguousReviewFile e) {
            return Optional.of("the reviews directory now has more than one review file for PR "
                    + prior.pr().value() + ", so this run's promotion would not be its own: " + e.getMessage());
        }
        Optional<String> sha = now.map(r -> ReviewFiles.sha256(r.bytes()));
        Optional<String> name = now.map(ExistingReview::name);
        if (sha.equals(prior.previousSha256()) && name.equals(prior.reviewName())) {
            return Optional.empty();
        }
        String path = settings.reviewsDir()
                .resolve(name.or(prior::reviewName).orElse("the PR's review file"))
                .toString();
        return Optional.of(path
                + (prior.previousSha256().isEmpty()
                        ? " was written after this review started without one"
                        : now.isEmpty() ? " is gone since this review read it" : " changed since this review read it")
                + " (another review's export, or an edit by hand), so a resume would end PROMOTION_CONFLICT after"
                + " spending its budget. Start a new review, which reads the file as it is");
    }

    private ReviewOutcome runAndReconcile(
            Attempt attempt,
            JobToken token,
            RunDirectory directory,
            Optional<ExistingReview> previous,
            LocalDate skillVersion,
            String kind,
            RunRequest request)
            throws IOException, InterruptedException {
        JobId job = attempt.job();
        JobContext context = attempt.context();
        PrNumber pr = attempt.pr();
        stage(job, "run");
        RunOutcome outcome = call(job, context, kind, request);
        Optional<ReviewOutcome> stopped = stopUnlessSucceeded(context, outcome);
        if (stopped.isPresent()) {
            return stopped.get();
        }
        context.completeStage("run");

        // One repair per job, counted across resumes (DESIGN §7.7)
        boolean repaired = runs.calls(job).stream().anyMatch(c -> c.kind().equals("repair"));
        Staged staged;
        ReviewFileView view;
        while (true) {
            Optional<Staged> picked = pick(outcome, pr);
            if (picked.isEmpty()) {
                List<String> skipped = outcome.skippedReviews().stream()
                        .filter(s -> s.name().equals("*") || ReviewFiles.isReviewFileName(s.name(), pr))
                        .map(s -> s.name() + " (" + s.reason() + ")")
                        .toList();
                if (!skipped.isEmpty()) {
                    // The agent wrote a review file the runner would not copy: too large, not a regular file, or a
                    // link swapped in. Nothing of it is read
                    return ReviewOutcome.of(
                            JobStatus.NEEDS_ATTENTION,
                            "REVIEW_FILE_SKIPPED",
                            "the run's review file was not copied out of work/review: " + skipped);
                }
                return ReviewOutcome.of(
                        JobStatus.NEEDS_ATTENTION,
                        "NO_REVIEW_FILE",
                        "the run wrote no review file for PR " + pr.value() + ", or more than one: "
                                + outcome.reviewSnapshot().stream()
                                        .map(RunOutcome.ReviewSnapshot::name)
                                        .toList());
            }
            staged = picked.get();
            if (previous.isPresent() && !previous.get().name().equals(staged.name())) {
                return ReviewOutcome.of(
                        JobStatus.NEEDS_ATTENTION,
                        "REVIEW_FILE_RENAMED",
                        "the run wrote " + staged.name() + " but the review file is "
                                + previous.get().name());
            }

            stage(job, "head-check");
            ParseResult parsed = parser.parse(staged.bytes());
            if (parsed.file().isEmpty()) {
                return ReviewOutcome.of(
                        JobStatus.NEEDS_ATTENTION,
                        "PARSE_FAILED",
                        "the review file did not parse: " + parsed.problems());
            }
            view = parsed.file().get().buildView();
            Optional<String> mismatch = headMismatch(view, attempt.head(), attempt.mergeBase());
            if (mismatch.isPresent()) {
                return ReviewOutcome.of(JobStatus.NEEDS_ATTENTION, "HEAD_MISMATCH", mismatch.get());
            }
            context.completeStage("head-check");

            stage(job, "lint");
            Optional<LintResult> linted = lint(staged, pr, skillVersion, previous);
            if (linted.isEmpty()) {
                return failed(
                        "LINT_INPUT_CHANGED",
                        "the copy of the review file lint read changed while it ran, so its result is not trusted");
            }
            LintResult lint = linted.get();
            runs.recordLint(job, lint.rawOutput());
            if (lint.passed()) {
                context.completeStage("lint");
                break;
            }
            if (lint.outcome() == LintResult.Outcome.LINTER_ERROR) {
                return ReviewOutcome.of(
                        JobStatus.NEEDS_ATTENTION, "LINT_ERROR", "review_lint.py could not run: " + lint.rawOutput());
            }
            if (repaired) {
                return ReviewOutcome.of(
                        JobStatus.NEEDS_ATTENTION, "LINT_FAILED", "lint failed after one repair: " + lint.violations());
            }
            repaired = true;
            stage(job, "repair");
            if (context.isCancelled()) {
                return stopped(context);
            }
            Optional<String> session =
                    outcome.sessionId().or(() -> runs.find(job).flatMap(r -> r.sessionId()));
            if (session.isEmpty()) {
                return failed("NO_SESSION", "the run has no session to repair");
            }
            Optional<BigDecimal> budget = budget(job, context);
            if (budget.isEmpty()) {
                return noBudget();
            }
            double sessionCost =
                    runs.find(job).map(ReviewRuns.ReviewRun::sessionCostUsd).orElse(0.0);
            // The first token was valid for one call's maximum duration from the start of the run (W5)
            token.renew(directory.mcpConfigFile());
            outcome = call(
                    job,
                    context,
                    "repair",
                    RunRequest.resume(
                            directory,
                            session.get(),
                            repairPrompt(lint),
                            attempt.choice().model(),
                            attempt.choice().effort(),
                            budget.get(),
                            expectations(skillVersion),
                            sessionCost));
            stopped = stopUnlessSucceeded(context, outcome);
            if (stopped.isPresent()) {
                return stopped.get();
            }
            context.completeStage("repair");
        }

        // The view of the bytes that passed the head check and lint
        stage(job, "parse");
        context.completeStage("parse");

        stage(job, "promote");
        if (context.isCancelled()) {
            return stopped(context);
        }
        Path target = settings.reviewsDir().resolve(staged.name());
        Files.createDirectories(settings.reviewsDir());
        // F9-3: recorded before the file is written, so a process stopped between the two leaves a promotion the next
        // start can check against the file, rather than a promoted file the store never learns of
        runs.recordPromotion(job, target, staged.sha256());
        Promoter.PromotionResult promoted;
        try {
            promoted = ports.promoter().promote(staged.bytes(), target, previous.map(ExistingReview::bytes));
        } catch (RuntimeException e) {
            runs.clearPromotion(job);
            throw e;
        }
        if (promoted instanceof Promoter.PromotionResult.Conflict conflict) {
            runs.clearPromotion(job);
            runs.recordConflict(job, conflict.threeWayDiff());
            return ReviewOutcome.of(
                    JobStatus.NEEDS_ATTENTION,
                    "PROMOTION_CONFLICT",
                    target + " changed outside Skeptic during the job. Nothing was overwritten. The staged file is "
                            + staged.copy());
        }
        // The path bin/skeptic prints at the end of `review --wait` (DESIGN §5.4)
        ports.events().emit(job, "review-file", target.toString());
        // The entry the run wrote, for the history to pair it exactly (UX3-4)
        LogEntryEvents.emitWritten(ports.events(), job, previous.map(ExistingReview::bytes), staged.bytes());
        context.completeStage("promote");

        // Only now: the findings store must describe the review file on disk, so nothing merges before promotion.
        // A cancel from here on changes nothing: the file is promoted, so its findings are merged
        stage(job, "merge");
        try {
            ports.merger().mergeAndPersist(pr, view, job, Actor.reviewJob(job), EventOperation.MERGED);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Merging the promoted review file of " + job + " failed", e);
            return ReviewOutcome.of(
                    JobStatus.NEEDS_ATTENTION,
                    "MERGE_FAILED",
                    "the review file was promoted to " + target + " but its findings were not stored (" + e.getMessage()
                            + "). Skeptic merges it again at its next start");
        }
        runs.recordMerged(job, ports.clock().instant());
        context.completeStage("merge");
        // Overlay findings submitted during the job stay queued proposals: applying them is M4 (DESIGN §7.7 step 7)
        return ReviewOutcome.succeeded();
    }

    /**
     * Lints a copy of the checked bytes in a fresh directory only Skeptic writes, so the result is about the bytes
     * that get promoted and not about whatever is at the snapshot's path by then (W6). Empty if the copy changed
     * while lint ran.
     */
    private Optional<LintResult> lint(
            Staged staged, PrNumber pr, LocalDate skillVersion, Optional<ExistingReview> previous) throws IOException {
        Path dir = Files.createTempDirectory("skeptic-lint-");
        try {
            Path file = dir.resolve(staged.name());
            Files.write(file, staged.bytes());
            Optional<Path> history = Optional.empty();
            if (previous.isPresent()) {
                Path copy = dir.resolve("previous.md");
                Files.write(copy, previous.get().bytes());
                history = Optional.of(copy);
            }
            LintResult result = ports.lint().lint(file, pr, skillVersion, history);
            if (!ReviewFiles.sha256(Files.readAllBytes(file)).equals(staged.sha256())) {
                return Optional.empty();
            }
            return Optional.of(result);
        } finally {
            ReviewFiles.deleteTree(dir);
        }
    }

    /** The review file the runner copied out of {@code work/review}, checked against the digest it recorded. */
    private static final class Staged {
        private final String name;
        private final Path copy;
        private final byte[] bytes;
        private final String sha256;

        Staged(String name, Path copy, byte[] bytes, String sha256) {
            this.name = name;
            this.copy = copy;
            this.bytes = bytes.clone();
            this.sha256 = sha256;
        }

        String name() {
            return name;
        }

        Path copy() {
            return copy;
        }

        byte[] bytes() {
            return bytes.clone();
        }

        String sha256() {
            return sha256;
        }
    }

    /**
     * The job's MCP token. Each {@code claude} call gets a fresh one valid for a call's maximum duration, and every
     * token issued is revoked by {@link #close()} at the latest.
     */
    private final class JobToken implements AutoCloseable {
        private final ReviewScope scope;
        private BearerToken current;

        JobToken(ReviewScope scope) {
            this.scope = scope;
            this.current = ports.tokens().issue(scope, settings.tokenValidity());
        }

        String value() {
            return current.value();
        }

        void write(Path mcpConfig) throws IOException {
            ReviewFiles.writeMcpConfig(mcpConfig, settings.mcpUrl(), current.value());
        }

        /** Replaces the token with a fresh one in {@code mcpConfig} and revokes the old one. */
        void renew(Path mcpConfig) throws IOException {
            BearerToken old = current;
            current = ports.tokens().issue(scope, settings.tokenValidity());
            ports.tokens().revoke(old);
            write(mcpConfig);
        }

        @Override
        public void close() {
            ports.tokens().revoke(current);
        }
    }

    private static Optional<Staged> pick(RunOutcome outcome, PrNumber pr) throws IOException {
        List<RunOutcome.ReviewSnapshot> candidates = outcome.reviewSnapshot().stream()
                .filter(s -> ReviewFiles.isReviewFileName(s.name(), pr))
                .toList();
        if (candidates.size() != 1) {
            return Optional.empty();
        }
        RunOutcome.ReviewSnapshot snapshot = candidates.getFirst();
        byte[] bytes = Files.readAllBytes(snapshot.copy());
        if (!ReviewFiles.sha256(bytes).equals(snapshot.sha256())) {
            throw new IOException("the snapshot " + snapshot.copy() + " changed after the run");
        }
        return Optional.of(new Staged(snapshot.name(), snapshot.copy(), bytes, snapshot.sha256()));
    }

    /** DESIGN §7.7 step 1: {@code Reviewed at head} and {@code Base SHA} must be the pinned values. */
    private static Optional<String> headMismatch(ReviewFileView view, CommitSha head, CommitSha mergeBase) {
        Optional<Metadata> metadata = view.metadata();
        if (metadata.isEmpty()) {
            return Optional.of("the review file has no metadata table, so its head can't be checked");
        }
        String reviewed = bare(metadata.get().reviewedAtHead());
        if (!reviewed.equals(head.hex())) {
            return Optional.of("Reviewed at head is " + reviewed + ", the job pinned " + head.hex());
        }
        String base = metadata.get().baseSha().map(ReviewHandler::bare).orElse("");
        if (!base.equals(mergeBase.hex())) {
            return Optional.of("Base SHA is " + base + ", the job pinned merge-base " + mergeBase.hex());
        }
        return Optional.empty();
    }

    private static String bare(String value) {
        return value.replace("`", "").strip();
    }

    private RunOutcome call(JobId job, JobContext context, String kind, RunRequest request)
            throws InterruptedException {
        int seq = runs.nextCallSeq(job);
        Instant started = ports.clock().instant();
        // The live trace of a later call adds to the job's earlier calls rather than starting from zero (UX4-2)
        List<ReviewRuns.Call> earlier = runs.calls(job);
        TraceSteps.Seed seed = new TraceSteps.Seed(
                earlier.stream().mapToDouble(ReviewRuns.Call::costUsd).sum(),
                earlier.stream().mapToLong(ReviewRuns.Call::tokensIn).sum(),
                earlier.stream().mapToLong(ReviewRuns.Call::tokensOut).sum(),
                earlier.stream().mapToInt(ReviewRuns.Call::turns).sum());
        ProgressListener listener = new ProgressListener(
                ports.events(),
                job,
                session -> {
                    runs.recordSession(job, session);
                    context.setSessionId(session);
                },
                TracePrices.bundled(),
                seed,
                request.priorSessionCostUsd());
        RunHandle handle = ports.runner().start(request, listener);
        RunOutcome outcome;
        try {
            outcome = awaitOrCancel(handle, context);
        } catch (InterruptedException e) {
            // Stop claude, then keep what the call cost and reported before the job ends INTERRUPTED (W3)
            handle.cancel();
            Optional<RunOutcome> ended = handle.await(STOP_WAIT);
            if (ended.isPresent()) {
                listener.finish();
                record(job, context, seq, kind, ended.get(), started);
            }
            throw e;
        }
        // A usage step still waiting for room is stored, also for a cancelled call or one the cost cap stopped (UX4-6)
        listener.finish();
        record(job, context, seq, kind, outcome, started);
        return outcome;
    }

    private void record(JobId job, JobContext context, int seq, String kind, RunOutcome outcome, Instant started) {
        runs.recordCall(job, seq, kind, outcome);
        outcome.sessionId().ifPresent(context::setSessionId);
        for (var failure : outcome.assertionFailures()) {
            ports.events().emit(job, "assertion-failed", failure.code());
        }
        if (outcome.hasFlaggedDenials()) {
            ports.events()
                    .emit(job, "flagged-denials", outcome.permissionDenials().size() + " permission denials");
        }
        recordTotals(job, context, Duration.between(started, ports.clock().instant()));
    }

    private static RunOutcome awaitOrCancel(RunHandle handle, JobContext context) throws InterruptedException {
        while (true) {
            Optional<RunOutcome> done = handle.await(POLL);
            if (done.isPresent()) {
                return done.get();
            }
            if (context.isCancelled()) {
                handle.cancel();
                return handle.await();
            }
        }
    }

    private void recordTotals(JobId job, JobContext context, Duration lastCall) {
        List<ReviewRuns.Call> calls = runs.calls(job);
        double cost = calls.stream().mapToDouble(ReviewRuns.Call::costUsd).sum();
        context.recordCost(
                BigDecimal.valueOf(cost).setScale(6, RoundingMode.HALF_UP),
                calls.stream().mapToInt(ReviewRuns.Call::tokensIn).sum(),
                calls.stream().mapToInt(ReviewRuns.Call::tokensOut).sum(),
                calls.stream().mapToInt(ReviewRuns.Call::turns).sum(),
                lastCall);
    }

    /**
     * Maps a call that didn't succeed onto the job states of DESIGN §5.2. A run the runner stopped because it was
     * closed ({@code RUNNER_CLOSED}), or one cancelled while the queue shut down, is {@code INTERRUPTED}: it
     * resumes. The runner's other codes ({@code NO_SYSTEM_INIT}, {@code SKILL_EXPANSION_UNVERIFIED},
     * {@code STREAM_LINE_TOO_LONG}...) keep the status it gave them.
     */
    private Optional<ReviewOutcome> stopUnlessSucceeded(JobContext context, RunOutcome outcome) {
        String code = outcome.reasonCode().orElse("UNKNOWN");
        String message = outcome.reasonMessage().orElse(code);
        if (code.equals("RUNNER_CLOSED")) {
            return Optional.of(interrupted());
        }
        return switch (outcome.status()) {
            case SUCCEEDED -> Optional.empty();
            case CANCELLED ->
                Optional.of(
                        context.isShuttingDown()
                                ? interrupted()
                                : ReviewOutcome.of(JobStatus.CANCELLED, code, message));
            case ABORTED, REFUSED -> Optional.of(ReviewOutcome.of(JobStatus.ABORTED, code, message));
            case BUDGET_EXCEEDED ->
                Optional.of(ReviewOutcome.of(
                        JobStatus.BUDGET_EXCEEDED, code, message + ". Resumable within the PR cost cap"));
            // PAUSED_BY_SLEEP or NETWORK_LOST (JOB-2): the session resumes, the run is no failure
            case INTERRUPTED -> Optional.of(ReviewOutcome.of(JobStatus.INTERRUPTED, code, message));
            case FAILED -> Optional.of(ReviewOutcome.of(JobStatus.FAILED, code, message));
        };
    }

    /**
     * The lesser of the per-type default and what remains under the PR cap, less what this attempt already spent
     * (a repair). Empty when nothing remains.
     */
    private Optional<BigDecimal> budget(JobId job, JobContext context) {
        BigDecimal remaining = context.remainingBudget().orElse(settings.typeBudgetUsd());
        BigDecimal spent = BigDecimal.valueOf(
                runs.calls(job).stream().mapToDouble(ReviewRuns.Call::costUsd).sum());
        BigDecimal budget =
                settings.typeBudgetUsd().min(remaining.subtract(spent)).setScale(2, RoundingMode.DOWN);
        return budget.signum() > 0 ? Optional.of(budget) : Optional.empty();
    }

    private StartupExpectations expectations(LocalDate skillVersion) {
        // The skeptic server's whole tool set: a missing tool or an extra one aborts the run
        return StartupExpectations.reviewExact(Optional.of(skillVersion.toString()), settings.expectedMcpTools());
    }

    private Optional<LocalDate> skillVersion() throws IOException {
        return ReviewFiles.skillVersion(settings.skillDir()).map(LocalDate::parse);
    }

    private String cliVersion() {
        return CliIdentity.cliVersion(
                        ports.processes(),
                        ports.runner().settings().claudeExecutable(),
                        ports.runner().settings().home())
                .orElse("unknown");
    }

    private Set<FindingFileId> findingIds(Optional<ExistingReview> previous) {
        return previous.flatMap(p -> parser.parse(p.bytes()).file())
                .map(f -> f.buildView().findings().stream().map(Finding::id).collect(Collectors.toSet()))
                .orElse(Set.of());
    }

    /** The repair prompt, with at most {@link #REPAIR_LINT_LIMIT} characters of lint output (W6). */
    static String repairPrompt(LintResult lint) {
        return "Skeptic ran review_lint.py on the review file you wrote and it failed. Fix every error below in the"
                + " review file under $REVIEWS_DIR, then run the linter again.\n\nLint output:\n\n```\n"
                + ReviewOutcome.cut(lint.rawOutput(), REPAIR_LINT_LIMIT).replace("```", "'''") + "\n```";
    }

    /** {@code control/previous.md}: the copy of the review file at job start that a resume reads. */
    private static Path previousCopy(RunDirectory directory) {
        return directory.control().resolve("previous.md");
    }

    /** The run directory of an earlier attempt, with the layout {@code RunDirectoryBuilder} creates (DESIGN §7.2). */
    private static RunDirectory directory(ReviewRuns.ReviewRun prior) {
        Path root = prior.runDirectory();
        Path control = root.resolve("control");
        Path work = root.resolve("work");
        return new RunDirectory(
                root.resolve("repo"),
                work,
                root.resolve("config"),
                control,
                control.resolve("settings.json"),
                control.resolve("mcp.json"),
                control.resolve("addendum.md"),
                work.resolve("review"),
                prior.skillSha256().orElse(""));
    }

    private void stage(JobId job, String name) {
        ports.events().emit(job, "stage-started", name);
    }

    private static ReviewOutcome failed(String code, String reason) {
        return ReviewOutcome.of(JobStatus.FAILED, code, reason);
    }

    /**
     * The job's context says it was cancelled: by the user ({@code CANCELLED}), or by the queue shutting down
     * ({@link JobContext#isShuttingDown()}), which marks the job {@code INTERRUPTED} so its session resumes.
     */
    private static ReviewOutcome stopped(JobContext context) {
        return context.isShuttingDown()
                ? interrupted()
                : ReviewOutcome.of(JobStatus.CANCELLED, "CANCELLED", "cancelled by the user");
    }

    private static ReviewOutcome interrupted() {
        return ReviewOutcome.of(
                JobStatus.INTERRUPTED, "INTERRUPTED", "Skeptic stopped mid-job. The run's session can be resumed");
    }

    private static ReviewOutcome noBudget() {
        return ReviewOutcome.of(
                JobStatus.BUDGET_EXCEEDED, "NO_BUDGET", "nothing remains under the PR cost cap for another call");
    }
}
