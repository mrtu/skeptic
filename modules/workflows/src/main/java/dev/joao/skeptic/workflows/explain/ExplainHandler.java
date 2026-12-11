package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.ai.rundir.ExplainDirectory;
import dev.joao.skeptic.ai.rundir.ExplainDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.ExplainDirectoryResult;
import dev.joao.skeptic.ai.rundir.ExplainSpec;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.RunHandle;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.internal.explain.ExplainInputs;
import dev.joao.skeptic.workflows.internal.explain.ExplanationRepository;
import dev.joao.skeptic.workflows.internal.review.ProgressListener;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import dev.joao.skeptic.workflows.internal.trace.TracePrices;
import dev.joao.skeptic.workflows.internal.trace.TraceSteps;
import dev.joao.skeptic.workflows.review.JobLookup;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * The {@code EXPLAIN} job (AI-9, explain-mode §7.1): an agent's explanation of a PR's impacted flows, one paragraph
 * per story and a note per stage, run only because the user asked through {@code POST /api/prs/{n}/explain}. It runs
 * an agent over untrusted text (the PR's code and diff, the overlay, the review's findings and hints), so every
 * difference from a review is a narrowing, as for an ask: no clone, no shell, no write tool, the PR's read tools and
 * one submit tool, and its only output is the explanation through the {@link ExplainSink}.
 *
 * <ol>
 *   <li><b>prepare:</b> params {@code {request}}, a request the API wrote and no job claimed: the job claims it once,
 *       so a job not started by the user's POST, or one replayed, never runs. Pins the request's head and plan (the
 *       {@code ANALYSE} job that built it), needs the pre-flight gate open and some budget: the lesser of
 *       {@link ExplainSettings#budgetUsd()} and what remains under the PR head's cap. Records the overlay commits of
 *       the modules the stories touch, writes the run directory and issues an {@link ExplainScope} token valid for
 *       {@link ExplainSettings#maxDuration()}.
 *   <li><b>run:</b> {@code claude} with that budget, the live trace through the review's {@link ProgressListener}, its
 *       cost recorded whatever the ending. Its run time is measured on the {@link Downtime} clock, so the Mac's sleep
 *       never counts against {@link ExplainSettings#maxDuration()}.
 *   <li><b>seal:</b> {@link ExplainSink#seal}, and the explanation stored with the request. Every other ending is
 *       stored in Skeptic's words with its reason code, never model text. The token is revoked however the job ends.
 * </ol>
 *
 * <p>Never resumed: an interrupted explanation ends {@code INTERRUPTED} and the user asks again.
 */
public final class ExplainHandler implements JobHandler {
    /** The stages recorded for the UI. */
    public static final List<String> STAGES = List.of("prepare", "run", "seal");

    private static final System.Logger log = System.getLogger(ExplainHandler.class.getName());
    private static final Duration POLL = Duration.ofMillis(100);
    /** How long an interrupted call may take to stop, so its cost and session are still recorded. */
    private static final Duration STOP_WAIT = Duration.ofSeconds(30);
    /** How often a job waiting for the Mac to be awake checks again. */
    static final Duration AWAKE_POLL = Duration.ofMillis(200);

    /**
     * What the handler reads and writes through.
     *
     * @param plans the plans the analyse job stored
     * @param diffs the PR's diff, for the hunks inside the stories' symbols
     * @param codeFacts the index, for the symbols' signatures and lines
     * @param findingQuery the PR's findings, placed on the stories
     * @param anchors carries the findings' anchors to the pinned head
     * @param hints the review's hints, placed on the stories
     * @param overlay the overlay's notes and modules' commits
     * @param sink where {@code submit_explanation} keeps the explanation, sealed by this handler
     * @param directories builds the explanation's run directory
     * @param tokens issues and revokes the job's explain token
     * @param downtime the Mac's down time: the run waits for it to be awake, and its maximum duration is measured on
     *     its monotonic clock
     * @param dataSource {@code skeptic.db}, for {@code explanation}
     */
    public record Ports(
            JobLookup jobs,
            PrSnapshots snapshots,
            StoredPlans plans,
            DiffSource diffs,
            CodeFacts codeFacts,
            FindingQuery findingQuery,
            AnchorService anchors,
            ExplainHints hints,
            ExplainOverlay overlay,
            ExplainSink sink,
            ExplainDirectoryBuilder directories,
            ClaudeRunner runner,
            PreflightGate gate,
            TokenIssuer tokens,
            JobEvents events,
            Downtime downtime,
            DataSource dataSource,
            Clock clock) {}

    private final ExplainSettings settings;
    private final Ports ports;
    private final ExplanationRepository explanations;

    public ExplainHandler(ExplainSettings settings, Ports ports) {
        this.settings = settings;
        this.ports = ports;
        this.explanations = new ExplanationRepository(ports.dataSource());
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
     * Explains and ends the job (DESIGN §5.2): returns on an explanation, throws a {@link JobOutcomeException} for every
     * other ending. A user's cancel and a shutdown return: the queue already holds {@code CANCELLED} or
     * {@code INTERRUPTED}.
     */
    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        ExplainOutcome outcome = explain(job, params, context);
        if (outcome.status() == JobStatus.CANCELLED
                || (outcome.status() == JobStatus.INTERRUPTED && context.isCancelled())) {
            return;
        }
        context.outcomeReached();
        switch (outcome.status()) {
            case SUCCEEDED -> {
                // The queue records SUCCEEDED on return
            }
            case NEEDS_ATTENTION, ABORTED, BUDGET_EXCEEDED, FAILED, INTERRUPTED ->
                throw new JobOutcomeException(new JobOutcome(outcome.status(), outcome.reasonText()));
            case QUEUED, RUNNING, CANCELLED ->
                throw new IllegalStateException("an explanation can't end " + outcome.status());
        }
    }

    /** Runs the job and returns how it ended, with the explanation stored. */
    public ExplainOutcome explain(JobId job, String params, JobContext context) throws InterruptedException {
        Run run = new Run(job);
        ExplainOutcome outcome;
        try {
            outcome = prepareAndRun(run, params, context);
        } catch (InterruptedException e) {
            end(run, interrupted());
            throw e;
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Explanation " + job + " failed", e);
            outcome = ExplainOutcome.of(JobStatus.FAILED, "INTERNAL_ERROR", String.valueOf(e.getMessage()));
        }
        return end(run, outcome);
    }

    /** What one job learnt as it went: whether it claimed its request, and its token once issued. */
    private static final class Run {
        final JobId job;
        boolean claimed;
        Optional<ExplainScope> scope = Optional.empty();

        Run(JobId job) {
            this.job = job;
        }
    }

    /** Seals, revokes the token and records the ending, whatever happened. */
    private ExplainOutcome end(Run run, ExplainOutcome outcome) {
        ExplainOutcome ended = outcome;
        Optional<Explanation> explanation = Optional.empty();
        if (run.claimed) {
            try {
                explanation = ports.sink().seal(run.job);
                if (ended.status() == JobStatus.SUCCEEDED && explanation.isEmpty()) {
                    ended = ExplainOutcome.of(
                            JobStatus.FAILED,
                            "NO_EXPLANATION",
                            "the agent ended without submit_explanation. Its result text is in the trace only");
                }
            } catch (RuntimeException e) {
                log.log(System.Logger.Level.ERROR, "Could not seal explanation " + run.job, e);
                if (ended.status() == JobStatus.SUCCEEDED) {
                    ended = ExplainOutcome.of(JobStatus.FAILED, "SEAL_FAILED", String.valueOf(e.getMessage()));
                }
            }
        }
        run.scope.ifPresent(this::revoke);
        if (run.claimed) {
            // A submission is kept with any ending: a run stopped at its budget may still have explained
            explanations.finish(
                    run.job,
                    ended.status(),
                    ended.code(),
                    Optional.of(ended.reason()),
                    explanation,
                    ports.clock().instant());
        }
        ports.events().emit(run.job, "explain-outcome", ended.describe());
        return ended;
    }

    private void revoke(ExplainScope scope) {
        try {
            ports.tokens().revokeExplain(scope);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Could not revoke the token of explanation " + scope.job(), e);
        }
    }

    private ExplainOutcome prepareAndRun(Run run, String params, JobContext context) throws InterruptedException {
        JobId job = run.job;
        stage(job, "prepare");
        Optional<Job> row = ports.jobs().find(job);
        if (row.isEmpty()) {
            return failed("JOB_NOT_FOUND", "no job " + job);
        }
        if (row.get().prNumber().isEmpty()) {
            return failed("NO_PR", "an explanation needs a PR number");
        }
        PrNumber pr = PrNumber.of(row.get().prNumber().getAsInt());
        ExplainParams explain;
        switch (ExplainParams.parse(params)) {
            case ExplainParams.Parsed.Valid valid -> explain = valid.params();
            case ExplainParams.Parsed.Invalid invalid -> {
                return failed("INVALID_PARAMS", invalid.reason());
            }
        }
        Optional<Explanations.Stored> request = explanations.find(explain.request());
        if (request.isEmpty() || !request.get().pr().equals(pr)) {
            return failed(
                    "NOT_REQUESTED",
                    "no explanation " + explain.request() + " of PR " + pr.value()
                            + " was asked for: an explanation starts only from POST /api/prs/{n}/explain");
        }
        if (request.get().job().filter(job::equals).isEmpty()) {
            // Bound to another job, or to none: only the job the API queued for it may run it
            return failed(
                    "NOT_REQUESTED",
                    "explanation " + explain.request() + " was not asked for with this job: an explanation starts only"
                            + " from POST /api/prs/{n}/explain");
        }
        if (!explanations.claim(explain.request(), job, ports.clock().instant())) {
            // Never resumed, never run twice: the request was claimed before
            return failed(
                    "ALREADY_RAN", "explanation " + explain.request() + " already ran. Ask again for a fresh one");
        }
        run.claimed = true;
        Explanations.Stored asked = request.get();
        CommitSha head = asked.head();

        Optional<PrSnapshot> snapshot = ports.snapshots().at(pr, head);
        if (snapshot.isEmpty()) {
            return failed("NO_SNAPSHOT", "no snapshot of PR " + pr.value() + " at " + head.hex() + ". Run sync first");
        }
        Optional<AnalysedPlan> plan = ports.plans().analysed(pr, head);
        if (plan.isEmpty() || !plan.get().job().equals(asked.plan())) {
            return failed(
                    "PLAN_CHANGED",
                    "the plan of PR " + pr.value() + " at " + head.shortHex()
                            + " is no longer the one asked about. Ask again");
        }
        if (plan.get().plan().stories().isEmpty()) {
            return failed("NO_STORIES", "the plan of PR " + pr.value() + " has no stories to explain");
        }
        Optional<String> refusal = ports.gate().refusal();
        if (refusal.isPresent()) {
            return ExplainOutcome.of(JobStatus.ABORTED, "PREFLIGHT_NOT_PASSED", refusal.get());
        }
        Optional<BigDecimal> budget = budget(context);
        if (budget.isEmpty()) {
            return ExplainOutcome.of(
                    JobStatus.BUDGET_EXCEEDED,
                    "NO_BUDGET",
                    "nothing remains under the PR head's cost cap for an explanation");
        }
        if (context.isCancelled() || !awake(job, context)) {
            return stopped(context);
        }
        Path runRoot = settings.runBaseDir().resolve(job.value());
        if (Files.exists(runRoot, LinkOption.NOFOLLOW_LINKS)) {
            return failed("RUN_DIRECTORY_EXISTS", "the run directory " + runRoot + " already exists");
        }

        CommitSha base = plan.get().mergeBase();
        PrDiff diff;
        try {
            diff = ports.diffs().diff(base, head);
        } catch (RuntimeException e) {
            return failed("DIFF_UNAVAILABLE", "the diff of PR " + pr.value() + " could not be read: " + e.getMessage());
        }
        ExplainInputs.Inputs inputs = ExplainInputs.of(
                plan.get().plan(),
                base,
                diff,
                new ExplainInputs.Sources(
                        ports.codeFacts(),
                        ports.anchors(),
                        ports.overlay(),
                        ports.hints(),
                        ports.findingQuery().findings(pr)));
        List<Explanations.ModuleCommit> overlay = new ArrayList<>();
        for (String module : inputs.modules()) {
            overlay.add(new Explanations.ModuleCommit(module, commitOf(module, head)));
        }
        explanations.started(job, overlay, budget.get(), runRoot);

        ExplainScope scope = new ExplainScope(job, pr, base, head, inputs.symbols());
        BearerToken token = ports.tokens().issueExplain(scope, settings.maxDuration());
        run.scope = Optional.of(scope);

        ExplainDirectoryResult built = ports.directories()
                .build(new ExplainSpec(pr, head, base, runRoot, settings.mcpUrl(), token.value(), inputs.stories()));
        if (built instanceof ExplainDirectoryResult.Invalid invalid) {
            return failed(
                    "RUN_DIRECTORY_INVALID",
                    "the run directory is invalid, claude was not started: " + String.join("; ", invalid.reasons()));
        }
        ExplainDirectory directory = ((ExplainDirectoryResult.Valid) built).directory();
        context.setModel(settings.model(), settings.effort());
        context.completeStage("prepare");
        if (context.isCancelled()) {
            return stopped(context);
        }

        stage(job, "run");
        RunRequest runRequest = RunRequest.explain(
                directory,
                settings.model(),
                settings.effort(),
                budget.get(),
                StartupExpectations.explain(settings.expectedMcpTools()));
        Call call = call(job, context, runRequest);
        Optional<ExplainOutcome> stopped = stopUnlessSucceeded(context, call);
        if (stopped.isPresent()) {
            return stopped.get();
        }
        context.completeStage("run");
        stage(job, "seal");
        context.completeStage("seal");
        return ExplainOutcome.explained();
    }

    private Optional<String> commitOf(String module, CommitSha head) {
        try {
            return ports.overlay().commitOf(module, head);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.WARNING, "No overlay commit for module " + module, e);
            return Optional.empty();
        }
    }

    /**
     * Waits until the Mac has been awake for {@link Downtime#MIN_AWAKE}, so a DarkWake never starts {@code claude}
     * (JOB-2). The wait is monotonic: it passes only while the Mac is awake.
     *
     * @return false when the job was cancelled meanwhile
     */
    private boolean awake(JobId job, JobContext context) throws InterruptedException {
        boolean announced = false;
        while (ports.downtime().awakeFor().compareTo(Downtime.MIN_AWAKE) < 0) {
            if (context.isCancelled()) {
                return false;
            }
            if (!announced) {
                ports.events()
                        .emit(
                                job,
                                "explain-waiting",
                                "Waiting for the Mac to be awake for " + Downtime.MIN_AWAKE.toSeconds()
                                        + " s: it has just woken, maybe only for a DarkWake.");
                announced = true;
            }
            Thread.sleep(AWAKE_POLL);
        }
        return true;
    }

    /** A call and whether it ran past the explanation's maximum duration. */
    private record Call(RunOutcome outcome, boolean timedOut) {}

    private Call call(JobId job, JobContext context, RunRequest request) throws InterruptedException {
        Instant started = ports.clock().instant();
        ProgressListener listener = new ProgressListener(
                ports.events(),
                job,
                session -> {
                    explanations.recordSession(job, session);
                    context.setSessionId(session);
                },
                TracePrices.bundled(),
                TraceSteps.Seed.NONE,
                0);
        RunHandle handle = ports.runner().start(request, listener);
        long deadline = ports.downtime().nanos() + settings.maxDuration().toNanos();
        Call call;
        try {
            call = awaitOrStop(handle, context, deadline);
        } catch (InterruptedException e) {
            handle.cancel();
            Optional<RunOutcome> ended = handle.await(STOP_WAIT);
            if (ended.isPresent()) {
                listener.finish();
                record(job, context, ended.get(), started);
            }
            throw e;
        }
        listener.finish();
        record(job, context, call.outcome(), started);
        return call;
    }

    /** Waits for the call, stopping it on a cancel or once it ran past the maximum duration, sleep not counted. */
    private Call awaitOrStop(RunHandle handle, JobContext context, long deadline) throws InterruptedException {
        while (true) {
            Optional<RunOutcome> done = handle.await(POLL);
            if (done.isPresent()) {
                return new Call(done.get(), false);
            }
            if (context.isCancelled()) {
                handle.cancel();
                return new Call(handle.await(), false);
            }
            if (ports.downtime().nanos() - deadline > 0) {
                handle.cancel();
                return new Call(handle.await(), true);
            }
        }
    }

    /** The call's cost, recorded against the PR head's cap whatever the ending, and its usage. */
    private void record(JobId job, JobContext context, RunOutcome outcome, Instant started) {
        int in = ReviewRunRepository.tokensIn(outcome.usage());
        int out = ReviewRunRepository.tokensOut(outcome.usage());
        explanations.recordCall(job, outcome.callCostUsd(), in, out, outcome.turns());
        outcome.sessionId().ifPresent(context::setSessionId);
        for (var failure : outcome.assertionFailures()) {
            ports.events().emit(job, "assertion-failed", failure.code());
        }
        if (outcome.hasFlaggedDenials()) {
            ports.events()
                    .emit(job, "flagged-denials", outcome.permissionDenials().size() + " permission denials");
        }
        context.recordCost(
                BigDecimal.valueOf(outcome.callCostUsd()).setScale(6, RoundingMode.HALF_UP),
                in,
                out,
                outcome.turns(),
                Duration.between(started, ports.clock().instant()));
    }

    /**
     * Maps a call that didn't succeed onto the job states. A call stopped at the maximum duration is {@code FAILED:
     * TIMED_OUT}. One stopped because the runner closed is {@code INTERRUPTED}, as is one the Mac's sleep or a network
     * loss stopped: never resumed.
     */
    private Optional<ExplainOutcome> stopUnlessSucceeded(JobContext context, Call call) {
        RunOutcome outcome = call.outcome();
        String code = outcome.reasonCode().orElse("UNKNOWN");
        String message = outcome.reasonMessage().orElse(code);
        if (call.timedOut()) {
            return Optional.of(ExplainOutcome.of(
                    JobStatus.FAILED,
                    "TIMED_OUT",
                    "the explanation ran past " + settings.maxDuration()
                            + " of run time (skeptic.explain.max-duration)"));
        }
        if (code.equals("RUNNER_CLOSED")) {
            return Optional.of(interrupted());
        }
        return switch (outcome.status()) {
            case SUCCEEDED -> Optional.empty();
            case CANCELLED -> Optional.of(stopped(context));
            case ABORTED, REFUSED -> Optional.of(ExplainOutcome.of(JobStatus.ABORTED, code, message));
            case BUDGET_EXCEEDED -> Optional.of(ExplainOutcome.of(JobStatus.BUDGET_EXCEEDED, code, message));
            case INTERRUPTED -> Optional.of(ExplainOutcome.of(JobStatus.INTERRUPTED, code, message));
            case FAILED -> Optional.of(ExplainOutcome.of(JobStatus.FAILED, code, message));
        };
    }

    /**
     * The lesser of {@code skeptic.explain.budget-usd} and what remains under the PR head's cap, to the cent. Empty
     * when nothing does.
     */
    private Optional<BigDecimal> budget(JobContext context) {
        BigDecimal remaining = context.remainingBudget().orElse(settings.budgetUsd());
        BigDecimal budget = settings.budgetUsd().min(remaining).setScale(2, RoundingMode.DOWN);
        return budget.signum() > 0 ? Optional.of(budget) : Optional.empty();
    }

    private void stage(JobId job, String name) {
        ports.events().emit(job, "stage-started", name);
    }

    private static ExplainOutcome failed(String code, String reason) {
        return ExplainOutcome.of(JobStatus.FAILED, code, reason);
    }

    /** Cancelled by the user, or interrupted by the queue shutting down. */
    private static ExplainOutcome stopped(JobContext context) {
        return context.isShuttingDown()
                ? interrupted()
                : ExplainOutcome.of(JobStatus.CANCELLED, "CANCELLED", "cancelled by the user");
    }

    private static ExplainOutcome interrupted() {
        return ExplainOutcome.of(
                JobStatus.INTERRUPTED,
                "INTERRUPTED",
                "Skeptic stopped mid-explanation. An explanation is not resumed: ask again");
    }
}
