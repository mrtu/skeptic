package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectoryResult;
import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.RunHandle;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.analyse.facts.FactsSummaryRenderer;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.ReviewScope;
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
import dev.joao.skeptic.git.JobClone;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.Metadata;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.workflows.internal.review.PrLocks;
import dev.joao.skeptic.workflows.internal.review.ProgressListener;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles.ExistingReview;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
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
 *   <li><b>prepare:</b> needs a snapshot and facts for the pinned (PR, head), a sync recording, and an open pre-flight
 *       gate. Under the per-PR lock it reads the review file (if any) as {@code previous.md}, issues an MCP token for
 *       the job's {@link ReviewScope}, builds the run directory, clones the repo at the pinned refs and copies the
 *       replay data.
 *   <li><b>run:</b> {@code claude} through {@link ClaudeRunner} with budget {@code min(type default, remaining cap)}.
 *   <li><b>head-check, lint, repair, parse, merge, promote</b> (DESIGN §7.7), on the runner's snapshot of the review
 *       file only, never on {@code work/review}.
 * </ol>
 *
 * <p>The token is revoked when the job stops, whatever the outcome. A {@code BUDGET_EXCEEDED} job handled again
 * resumes its session in the same run directory with a fresh token.
 */
public final class ReviewHandler implements JobHandler {
    /** The stages recorded for the UI. */
    public static final List<String> STAGES =
            List.of("prepare", "run", "head-check", "lint", "repair", "parse", "merge", "promote");

    static final String RESUME_PROMPT = "The run stopped when it reached its budget. Continue the review from where"
            + " you stopped and finish the review file.";

    private static final System.Logger log = System.getLogger(ReviewHandler.class.getName());
    private static final Duration POLL = Duration.ofMillis(100);

    /**
     * What the handler reads and writes through.
     *
     * @param tokens the MCP token issuer the {@code /mcp} transport validates against
     * @param lint {@code review_lint.py} of the user's skill (never the copy)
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

    public ReviewHandler(ReviewSettings settings, Ports ports) {
        this.settings = settings;
        this.ports = ports;
        this.runs = new ReviewRunRepository(ports.dataSource());
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        ReviewOutcome outcome = review(job, context);
        if (outcome.status() != JobStatus.SUCCEEDED && outcome.status() != JobStatus.CANCELLED) {
            throw new ReviewOutcomeException(outcome);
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

    /** Runs the job, or resumes a {@code BUDGET_EXCEEDED} one, and returns how it ended. */
    public ReviewOutcome review(JobId job, JobContext context) throws InterruptedException {
        ReviewOutcome outcome;
        try {
            outcome = reviewOrResume(job, context);
        } catch (InterruptedException e) {
            finishIfStarted(job, ReviewOutcome.of(JobStatus.CANCELLED, "INTERRUPTED", "the app stopped mid-job"));
            throw e;
        } catch (IOException | RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Review " + job + " failed", e);
            outcome = ReviewOutcome.of(JobStatus.FAILED, "INTERNAL_ERROR", String.valueOf(e.getMessage()));
        }
        finishIfStarted(job, outcome);
        ports.events().emit(job, "review-outcome", outcome.describe());
        return outcome;
    }

    private void finishIfStarted(JobId job, ReviewOutcome outcome) {
        if (runs.find(job).filter(r -> r.status() == JobStatus.RUNNING).isPresent()) {
            runs.finish(job, outcome, ports.clock().instant());
        }
    }

    private ReviewOutcome reviewOrResume(JobId jobId, JobContext context) throws IOException, InterruptedException {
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
            if (prior.get().status() != JobStatus.BUDGET_EXCEEDED) {
                return failed(
                        "ALREADY_RAN",
                        "this review job already ran and ended " + prior.get().status()
                                + ". Only a budget-exceeded review resumes. Enqueue a new review");
            }
            return resume(jobId, context, prior.get());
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
        if (context.isCancelled()) {
            return cancelled();
        }

        ReentrantLock lock = locks.of(pr);
        lockPr(jobId, pr, lock);
        try {
            return firstRun(jobId, context, pr, snapshot.get(), facts.get(), skillVersion.get(), replay.get());
        } finally {
            lock.unlock();
        }
    }

    private void lockPr(JobId job, PrNumber pr, ReentrantLock lock) throws InterruptedException {
        if (!lock.tryLock()) {
            ports.events().emit(job, "waiting-for-pr-lock", "another review of PR " + pr.value() + " is running");
            lock.lockInterruptibly();
        }
    }

    private ReviewOutcome firstRun(
            JobId job,
            JobContext context,
            PrNumber pr,
            PrSnapshot snapshot,
            FactsPack facts,
            LocalDate skillVersion,
            Path replay)
            throws IOException, InterruptedException {
        stage(job, "prepare");
        CommitSha head = snapshot.head();
        CommitSha mergeBase = snapshot.mergeBase();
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
        runs.start(
                job,
                pr,
                head,
                mergeBase,
                runRoot,
                previous.map(ExistingReview::name),
                previous.map(p -> ReviewFiles.sha256(p.bytes())),
                ports.clock().instant());

        ReviewScope scope = new ReviewScope(job, pr, mergeBase, head, findingIds(previous));
        BearerToken token = ports.tokens().issue(scope, settings.tokenValidity());
        try {
            RunSpec spec = new RunSpec(
                    pr,
                    head,
                    mergeBase,
                    runRoot,
                    settings.skillDir(),
                    settings.mcpUrl(),
                    token.value(),
                    settings.featureKeys(),
                    new FactsSummaryRenderer().render(facts),
                    settings.effort());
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
                // The copy lint reads lives where the agent can't write
                Files.write(previousCopy(directory), bytes);
                Files.write(directory.reviewsDir().resolve(previous.get().name()), bytes);
            }
            new JobClone(ports.processes(), directory.repo(), settings.mainClone(), settings.githubUrl())
                    .create(pr, snapshot.baseRef(), head, snapshot.baseTip());
            ReviewFiles.copyTree(replay, directory.control().resolve("replay"));
            context.setModel(settings.model(), settings.effort());
            context.setCliInfo(cliVersion(), directory.skillSha256());
            context.completeStage("prepare");
            if (context.isCancelled()) {
                return cancelled();
            }

            Optional<BigDecimal> budget = budget(job, context);
            if (budget.isEmpty()) {
                return noBudget();
            }
            RunRequest request = RunRequest.review(
                    directory, pr, settings.model(), settings.effort(), budget.get(), expectations(skillVersion));
            return runAndReconcile(
                    job, context, pr, head, mergeBase, directory, previous, skillVersion, "review", request);
        } finally {
            ports.tokens().revoke(token);
        }
    }

    private ReviewOutcome resume(JobId job, JobContext context, ReviewRuns.ReviewRun prior)
            throws IOException, InterruptedException {
        Optional<String> session = prior.sessionId();
        if (session.isEmpty()) {
            return failed("NO_SESSION", "the budget-exceeded run has no session to resume");
        }
        Optional<String> refusal = ports.gate().refusal();
        if (refusal.isPresent()) {
            return ReviewOutcome.of(JobStatus.ABORTED, "PREFLIGHT_NOT_PASSED", refusal.get());
        }
        Optional<LocalDate> skillVersion = skillVersion();
        if (skillVersion.isEmpty()) {
            return failed("SKILL_VERSION_UNKNOWN", "no 'Skill version: YYYY-MM-DD' in " + settings.skillDir());
        }
        PrNumber pr = prior.pr();
        ReentrantLock lock = locks.of(pr);
        lockPr(job, pr, lock);
        try {
            runs.markRunning(job);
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
            ReviewScope scope = new ReviewScope(job, pr, prior.mergeBase(), prior.head(), findingIds(previous));
            BearerToken token = ports.tokens().issue(scope, settings.tokenValidity());
            try {
                ReviewFiles.writeMcpConfig(directory.mcpConfigFile(), settings.mcpUrl(), token.value());
                Optional<BigDecimal> budget = budget(job, context);
                if (budget.isEmpty()) {
                    return noBudget();
                }
                RunRequest request = RunRequest.resume(
                        directory,
                        session.get(),
                        RESUME_PROMPT,
                        settings.model(),
                        settings.effort(),
                        budget.get(),
                        expectations(skillVersion.get()),
                        prior.sessionCostUsd());
                return runAndReconcile(
                        job,
                        context,
                        pr,
                        prior.head(),
                        prior.mergeBase(),
                        directory,
                        previous,
                        skillVersion.get(),
                        "resume",
                        request);
            } finally {
                ports.tokens().revoke(token);
            }
        } finally {
            lock.unlock();
        }
    }

    private ReviewOutcome runAndReconcile(
            JobId job,
            JobContext context,
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            RunDirectory directory,
            Optional<ExistingReview> previous,
            LocalDate skillVersion,
            String kind,
            RunRequest request)
            throws IOException, InterruptedException {
        stage(job, "run");
        RunOutcome outcome = call(job, context, kind, request);
        Optional<ReviewOutcome> stopped = stopUnlessSucceeded(outcome);
        if (stopped.isPresent()) {
            return stopped.get();
        }
        context.completeStage("run");

        boolean repaired = false;
        Staged staged;
        while (true) {
            Optional<Staged> picked = pick(outcome, pr);
            if (picked.isEmpty()) {
                return ReviewOutcome.of(
                        JobStatus.NEEDS_ATTENTION,
                        "NO_REVIEW_FILE",
                        "the run wrote no review file for PR " + pr.value() + ", or more than one: "
                                + outcome.reviewSnapshot().stream()
                                        .map(RunOutcome.ReviewSnapshot::name)
                                        .toList());
            }
            staged = picked.get();

            stage(job, "head-check");
            Optional<String> mismatch = headMismatch(staged.bytes(), head, mergeBase);
            if (mismatch.isPresent()) {
                return ReviewOutcome.of(JobStatus.NEEDS_ATTENTION, "HEAD_MISMATCH", mismatch.get());
            }
            context.completeStage("head-check");

            stage(job, "lint");
            LintResult lint = ports.lint()
                    .lint(
                            staged.copy(),
                            pr,
                            skillVersion,
                            previous.isPresent() ? Optional.of(previousCopy(directory)) : Optional.empty());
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
                return cancelled();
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
            outcome = call(
                    job,
                    context,
                    "repair",
                    RunRequest.resume(
                            directory,
                            session.get(),
                            repairPrompt(lint),
                            settings.model(),
                            settings.effort(),
                            budget.get(),
                            expectations(skillVersion),
                            sessionCost));
            stopped = stopUnlessSucceeded(outcome);
            if (stopped.isPresent()) {
                return stopped.get();
            }
            context.completeStage("repair");
        }

        stage(job, "parse");
        ParseResult parsed = parser.parse(staged.bytes());
        if (parsed.file().isEmpty()) {
            return ReviewOutcome.of(
                    JobStatus.NEEDS_ATTENTION, "PARSE_FAILED", "the review file did not parse: " + parsed.problems());
        }
        ReviewFileView view = parsed.file().get().buildView();
        context.completeStage("parse");

        stage(job, "merge");
        ports.merger().mergeAndPersist(pr, view, runs.submissions(job));
        context.completeStage("merge");

        stage(job, "promote");
        if (context.isCancelled()) {
            return cancelled();
        }
        if (previous.isPresent() && !previous.get().name().equals(staged.name())) {
            return ReviewOutcome.of(
                    JobStatus.NEEDS_ATTENTION,
                    "REVIEW_FILE_RENAMED",
                    "the run wrote " + staged.name() + " but the review file is "
                            + previous.get().name());
        }
        Path target = settings.reviewsDir().resolve(staged.name());
        Files.createDirectories(settings.reviewsDir());
        Promoter.PromotionResult promoted =
                ports.promoter().promote(staged.bytes(), target, previous.map(ExistingReview::bytes));
        if (promoted instanceof Promoter.PromotionResult.Conflict conflict) {
            runs.recordConflict(job, conflict.threeWayDiff());
            return ReviewOutcome.of(
                    JobStatus.NEEDS_ATTENTION,
                    "PROMOTION_CONFLICT",
                    target + " changed outside Skeptic during the job. Nothing was overwritten. The staged file is "
                            + staged.copy());
        }
        runs.recordPromotion(job, target, staged.sha256());
        context.completeStage("promote");
        // Overlay findings submitted during the job stay queued proposals: applying them is M4 (DESIGN §7.7 step 7)
        return ReviewOutcome.succeeded();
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
    private Optional<String> headMismatch(byte[] bytes, CommitSha head, CommitSha mergeBase) {
        Optional<Metadata> metadata =
                parser.parse(bytes).file().map(ReviewFile::buildView).flatMap(ReviewFileView::metadata);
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
        RunHandle handle = ports.runner().start(request, new ProgressListener(ports.events(), job));
        RunOutcome outcome;
        try {
            outcome = awaitOrCancel(handle, context);
        } catch (InterruptedException e) {
            handle.cancel();
            throw e;
        }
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
        return outcome;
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

    /** Maps a call that didn't succeed onto the job states of DESIGN §5.2. */
    private static Optional<ReviewOutcome> stopUnlessSucceeded(RunOutcome outcome) {
        String code = outcome.reasonCode().orElse("UNKNOWN");
        String message = outcome.reasonMessage().orElse(code);
        return switch (outcome.status()) {
            case SUCCEEDED -> Optional.empty();
            case CANCELLED -> Optional.of(ReviewOutcome.of(JobStatus.CANCELLED, code, message));
            case ABORTED, REFUSED -> Optional.of(ReviewOutcome.of(JobStatus.ABORTED, code, message));
            case BUDGET_EXCEEDED ->
                Optional.of(ReviewOutcome.of(
                        JobStatus.BUDGET_EXCEEDED, code, message + ". Resumable within the PR cost cap"));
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
        return StartupExpectations.review(Optional.of(skillVersion.toString()), settings.expectedMcpTools());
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

    static String repairPrompt(LintResult lint) {
        return "Skeptic ran review_lint.py on the review file you wrote and it failed. Fix every error below in the"
                + " review file under $REVIEWS_DIR, then run the linter again.\n\nLint output:\n\n```\n"
                + lint.rawOutput().replace("```", "'''") + "\n```";
    }

    /** {@code control/previous.md}: the copy of the review file at job start that lint and resume read. */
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

    private static ReviewOutcome cancelled() {
        return ReviewOutcome.of(JobStatus.CANCELLED, "CANCELLED", "cancelled by the user");
    }

    private static ReviewOutcome noBudget() {
        return ReviewOutcome.of(
                JobStatus.BUDGET_EXCEEDED, "NO_BUDGET", "nothing remains under the PR cost cap for another call");
    }
}
