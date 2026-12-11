package dev.joao.skeptic.workflows.ask;

import dev.joao.skeptic.ai.rundir.AskDirectory;
import dev.joao.skeptic.ai.rundir.AskDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.AskDirectoryResult;
import dev.joao.skeptic.ai.rundir.AskSpec;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.RunHandle;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.SealedAsk;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.PostOutcome;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.findings.thread.Threads;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.workflows.internal.ask.AskInputs;
import dev.joao.skeptic.workflows.internal.ask.AskRunRepository;
import dev.joao.skeptic.workflows.internal.review.ProgressListener;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import dev.joao.skeptic.workflows.internal.trace.TracePrices;
import dev.joao.skeptic.workflows.internal.trace.TraceSteps;
import dev.joao.skeptic.workflows.review.JobLookup;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * The {@code ASK} job on a finding (THR-4, finding-threads §2, §8): the agent's turn in one finding's thread. An AI job
 * on a lane of its own, so a reply never waits for a review. It runs an agent over untrusted text (the thread, the
 * finding, PR content), so every difference from a review is a narrowing: no clone, no shell, no write tool, one
 * finding's MCP tools, and its only outputs are a reply and at most five proposals through the {@link AskSink}.
 *
 * <ol>
 *   <li><b>prepare:</b> params {@code {target: FINDING, finding, message}}, the message being the latest user message
 *       of the finding's thread. Pins the PR head (the job row's, else the latest synced), needs the pre-flight gate
 *       open and some budget under the PR head's cap. Writes the run directory with the finding (its anchors carried
 *       to the head, with their state), the code around each anchor, the thread and a byte copy of the review file,
 *       and an {@link AskScope} token valid for {@link AskSettings#maxDuration()}.
 *   <li><b>run:</b> {@code claude} with {@code min(budget-usd, what remains under the cap)}, the live trace through
 *       the review's {@link ProgressListener}, its cost recorded whatever the ending. Its run time is measured on the
 *       {@link Downtime} clock, so the Mac's sleep never counts against {@link AskSettings#maxDuration()}.
 *   <li><b>seal:</b> {@link AskSink#seal}, which posts the reply as the agent's message (the pinned head, in reply to
 *       the user's message) with its proposals attached. Every other ending is a {@code SYSTEM} message in Skeptic's
 *       fixed words with the reason code ({@link AskOutcome#systemText()}), never model text. The token is revoked.
 * </ol>
 *
 * <p>Never resumed: an interrupted ask ends {@code INTERRUPTED} and the user asks again, a fresh session (§2.2).
 */
public final class AskHandler implements JobHandler {
    /** The stages recorded for the UI. */
    public static final List<String> STAGES = List.of("prepare", "run", "seal");

    private static final System.Logger log = System.getLogger(AskHandler.class.getName());
    private static final Duration POLL = Duration.ofMillis(100);
    /** How long an interrupted call may take to stop, so its cost and session are still recorded. */
    private static final Duration STOP_WAIT = Duration.ofSeconds(30);
    /** How often a job waiting for the Mac to be awake checks again. */
    static final Duration AWAKE_POLL = Duration.ofMillis(200);

    /**
     * What the handler reads and writes through.
     *
     * @param findingQuery the finding as the store has it
     * @param edits its text as the review file last had it ({@link PendingEdits#storedText})
     * @param history its events, for the changes {@code finding.md} lists
     * @param anchors carries its anchors to the pinned head
     * @param threads the finding's thread, read and posted to
     * @param sink where the MCP ask tools store the reply and the proposals, sealed by this handler
     * @param directories builds the ask's run directory
     * @param tokens issues and revokes the job's ask token
     * @param downtime the Mac's down time: the run waits for it to be awake, and its maximum duration is measured on its
     *     monotonic clock
     * @param dataSource {@code skeptic.db}, for {@code ask_run}
     */
    public record Ports(
            JobLookup jobs,
            PrSnapshots snapshots,
            GitObjects git,
            FindingQuery findingQuery,
            PendingEdits edits,
            FindingEvents history,
            AnchorService anchors,
            Threads threads,
            AskSink sink,
            AskDirectoryBuilder directories,
            ClaudeRunner runner,
            PreflightGate gate,
            TokenIssuer tokens,
            JobEvents events,
            Downtime downtime,
            DataSource dataSource,
            Clock clock) {}

    private final AskSettings settings;
    private final Ports ports;
    private final AskRunRepository runs;

    public AskHandler(AskSettings settings, Ports ports) {
        this.settings = settings;
        this.ports = ports;
        this.runs = new AskRunRepository(ports.dataSource());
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
     * Answers and ends the job (DESIGN §5.2): returns on a reply, throws a {@link JobOutcomeException} for every other
     * ending. A user's cancel and a shutdown return: the queue already holds {@code CANCELLED} or {@code INTERRUPTED}.
     */
    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        AskOutcome outcome = ask(job, params, context);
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
            case QUEUED, RUNNING, CANCELLED -> throw new IllegalStateException("an ask can't end " + outcome.status());
        }
    }

    /** Runs the job and returns how it ended, with the thread told. */
    public AskOutcome ask(JobId job, String params, JobContext context) throws InterruptedException {
        Turn turn = new Turn(job);
        AskOutcome outcome;
        try {
            outcome = answer(turn, params, context);
        } catch (InterruptedException e) {
            end(turn, interrupted());
            throw e;
        } catch (IOException | RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Ask " + job + " failed", e);
            outcome = AskOutcome.of(JobStatus.FAILED, "INTERNAL_ERROR", String.valueOf(e.getMessage()));
        }
        return end(turn, outcome);
    }

    /**
     * What one job learnt as it went: the thread it answers once its params checked, the token once issued, so the end
     * can seal, say how it ended and revoke whatever the ending.
     */
    private static final class Turn {
        final JobId job;
        Optional<Answering> answering = Optional.empty();
        Optional<AskScope> scope = Optional.empty();
        boolean started;

        Turn(JobId job) {
            this.job = job;
        }
    }

    /** The message a job answers, known once its params and thread checked. */
    private record Answering(ThreadMessage request, Optional<CommitSha> head) {}

    /** Seals, tells the thread how the turn ended, revokes the token and records the ending, whatever happened. */
    private AskOutcome end(Turn turn, AskOutcome outcome) {
        AskOutcome ended = outcome;
        Optional<String> reply = Optional.empty();
        Optional<String> system = Optional.empty();
        if (turn.answering.isPresent()) {
            Answering answering = turn.answering.get();
            try {
                SealedAsk sealed = ports.sink().seal(turn.job);
                reply = sealed.reply().map(SealedAsk.Reply::id);
                if (ended.status() == JobStatus.SUCCEEDED && reply.isEmpty()) {
                    ended = AskOutcome.of(
                            JobStatus.FAILED,
                            "NO_REPLY",
                            "the agent ended without thread_reply, "
                                    + sealed.proposals().size()
                                    + " proposal(s) kept. Its result text is in the trace only");
                }
            } catch (RuntimeException e) {
                log.log(System.Logger.Level.ERROR, "Could not seal ask " + turn.job, e);
                if (ended.status() == JobStatus.SUCCEEDED) {
                    ended = AskOutcome.of(JobStatus.FAILED, "SEAL_FAILED", String.valueOf(e.getMessage()));
                }
            }
            Optional<String> text = ended.systemText();
            if (text.isPresent()) {
                system = postSystem(turn.job, answering, text.get());
            }
        }
        turn.scope.ifPresent(this::revoke);
        if (turn.started) {
            runs.finish(
                    turn.job,
                    ended.status(),
                    ended.code(),
                    Optional.of(ended.reason()),
                    reply,
                    system,
                    ports.clock().instant());
        }
        ports.events().emit(turn.job, "ask-outcome", ended.describe());
        return ended;
    }

    private Optional<String> postSystem(JobId job, Answering answering, String text) {
        try {
            PostOutcome posted = ports.threads()
                    .post(
                            answering.request().finding(),
                            Author.system(),
                            text,
                            Optional.empty(),
                            Optional.of(job),
                            answering.head(),
                            Optional.of(answering.request().id()));
            return switch (posted) {
                case PostOutcome.Posted p -> Optional.of(p.message().id());
                case PostOutcome.Refused r -> {
                    log.log(
                            System.Logger.Level.WARNING,
                            "The system message of ask " + job + " was refused: " + r.reasons());
                    yield Optional.empty();
                }
            };
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Could not post the system message of ask " + job, e);
            return Optional.empty();
        }
    }

    private void revoke(AskScope scope) {
        try {
            ports.tokens().revokeAsk(scope);
        } catch (RuntimeException e) {
            log.log(System.Logger.Level.ERROR, "Could not revoke the token of ask " + scope.job(), e);
        }
    }

    private AskOutcome answer(Turn turn, String params, JobContext context) throws IOException, InterruptedException {
        JobId job = turn.job;
        stage(job, "prepare");
        Optional<Job> row = ports.jobs().find(job);
        if (row.isEmpty()) {
            return failed("JOB_NOT_FOUND", "no job " + job);
        }
        if (row.get().prNumber().isEmpty()) {
            return failed("NO_PR", "an ask needs a PR number");
        }
        PrNumber pr = PrNumber.of(row.get().prNumber().getAsInt());
        if (runs.find(job).isPresent()) {
            // Never resumed: the first attempt already answered the thread
            return failed("ALREADY_RAN", "this ask already ran. Ask again for a fresh reply");
        }
        AskParams ask;
        switch (AskParams.parse(params)) {
            case AskParams.Parsed.Valid valid -> ask = valid.params();
            case AskParams.Parsed.Invalid invalid -> {
                return failed("INVALID_PARAMS", invalid.reason());
            }
        }
        Optional<FindingView> finding = ports.findingQuery().finding(ask.finding());
        if (finding.isEmpty()) {
            return failed("FINDING_NOT_FOUND", "no finding " + ask.finding().value());
        }
        if (!finding.get().pr().equals(pr)) {
            return failed("INVALID_PARAMS", "finding " + ask.finding().value() + " is not of PR " + pr.value());
        }
        List<ThreadMessage> thread = ports.threads().of(ask.finding());
        Optional<ThreadMessage> request =
                thread.stream().filter(m -> m.id().equals(ask.message())).findFirst();
        if (request.isEmpty() || request.get().author().kind() != Author.Kind.USER) {
            return failed(
                    "INVALID_PARAMS", "message " + ask.message() + " is not a user's message in the finding's thread");
        }
        boolean later = thread.stream()
                .filter(m -> m.author().kind() == Author.Kind.USER)
                .anyMatch(m -> m.id().compareTo(ask.message()) > 0);
        if (later) {
            return failed(
                    "NOT_LATEST_MESSAGE",
                    "message " + ask.message() + " is not the thread's latest user message: ask about the latest");
        }

        // From here on, every ending is said in the thread
        Optional<CommitSha> pinned = row.get()
                .headSha()
                .filter(h -> !h.isBlank())
                .map(CommitSha::of)
                .or(() -> ports.snapshots().latest(pr).map(PrSnapshot::head));
        turn.answering = Optional.of(new Answering(request.get(), pinned));
        if (pinned.isEmpty()) {
            return failed("NO_SNAPSHOT", "PR " + pr.value() + " has not been synced. Run sync first");
        }
        CommitSha head = pinned.get();
        Optional<PrSnapshot> snapshot = ports.snapshots().at(pr, head);
        if (snapshot.isEmpty()) {
            return failed("NO_SNAPSHOT", "no snapshot of PR " + pr.value() + " at " + head.hex() + ". Run sync first");
        }
        Optional<String> refusal = ports.gate().refusal();
        if (refusal.isPresent()) {
            return AskOutcome.of(JobStatus.ABORTED, "PREFLIGHT_NOT_PASSED", refusal.get());
        }
        Optional<BigDecimal> budget = budget(context);
        if (budget.isEmpty()) {
            return AskOutcome.of(
                    JobStatus.BUDGET_EXCEEDED, "NO_BUDGET", "nothing remains under the PR head's cost cap for a reply");
        }
        if (context.isCancelled() || !awake(job, context)) {
            return stopped(context);
        }
        Path runRoot = settings.runBaseDir().resolve(job.value());
        if (Files.exists(runRoot, LinkOption.NOFOLLOW_LINKS)) {
            return failed("RUN_DIRECTORY_EXISTS", "the run directory " + runRoot + " already exists");
        }

        CommitSha base = snapshot.get().mergeBase();
        AskScope scope = new AskScope(job, pr, base, head, ask.finding(), ask.message());
        runs.start(new AskRunRepository.Start(
                job,
                pr,
                ask.finding(),
                ask.message(),
                head,
                base,
                runRoot,
                settings.model(),
                settings.effort(),
                budget.get(),
                ports.clock().instant()));
        turn.started = true;
        BearerToken token = ports.tokens().issueAsk(scope, settings.maxDuration());
        turn.scope = Optional.of(scope);

        AskSpec spec = new AskSpec(
                pr,
                head,
                base,
                runRoot,
                settings.mcpUrl(),
                token.value(),
                AskInputs.finding(
                        finding.get(),
                        ports.edits().storedText(ask.finding()),
                        ports.history().of(ask.finding(), Optional.empty(), AskInputs.MAX_CHANGES + 1),
                        ports.anchors(),
                        new Heads(head, base)),
                AskInputs.conversation(thread, request.get()),
                reviewFile(job, pr));
        AskDirectoryResult built = ports.directories().build(spec, ports.git());
        if (built instanceof AskDirectoryResult.Invalid invalid) {
            return failed(
                    "RUN_DIRECTORY_INVALID",
                    "the run directory is invalid, claude was not started: " + String.join("; ", invalid.reasons()));
        }
        AskDirectory directory = ((AskDirectoryResult.Valid) built).directory();
        context.setModel(settings.model(), settings.effort());
        context.completeStage("prepare");
        if (context.isCancelled()) {
            return stopped(context);
        }

        stage(job, "run");
        RunRequest runRequest = RunRequest.ask(
                directory,
                settings.model(),
                settings.effort(),
                budget.get(),
                StartupExpectations.ask(settings.expectedMcpTools()));
        Call call = call(job, context, runRequest);
        Optional<AskOutcome> stopped = stopUnlessSucceeded(context, call);
        if (stopped.isPresent()) {
            return stopped.get();
        }
        context.completeStage("run");
        stage(job, "seal");
        context.completeStage("seal");
        return AskOutcome.replied();
    }

    /**
     * The PR's review file, which the builder copies byte for byte into {@code context/review.md}. None when the PR
     * has none, or several (an {@code ask-review-file} event says so): the reply goes on without it.
     */
    private Optional<Path> reviewFile(JobId job, PrNumber pr) throws IOException {
        try {
            return ReviewFiles.existing(settings.reviewsDir(), pr)
                    .map(r -> settings.reviewsDir().resolve(r.name()));
        } catch (ReviewFiles.AmbiguousReviewFile e) {
            ports.events().emit(job, "ask-review-file", "not copied: " + e.getMessage());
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
                                "ask-waiting",
                                "Waiting for the Mac to be awake for " + Downtime.MIN_AWAKE.toSeconds()
                                        + " s: it has just woken, maybe only for a DarkWake.");
                announced = true;
            }
            Thread.sleep(AWAKE_POLL);
        }
        return true;
    }

    /** A call and whether it ran past the ask's maximum duration. */
    private record Call(RunOutcome outcome, boolean timedOut) {}

    private Call call(JobId job, JobContext context, RunRequest request) throws InterruptedException {
        Instant started = ports.clock().instant();
        ProgressListener listener = new ProgressListener(
                ports.events(),
                job,
                session -> {
                    runs.recordSession(job, session);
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

    /** Waits for the call, stopping it on a cancel or once it ran past the ask's maximum duration. */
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
        runs.recordCall(job, outcome.callCostUsd(), in, out, outcome.turns());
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
     * TIMED_OUT}. One stopped because the runner closed, or cancelled while the queue shut down, is {@code
     * INTERRUPTED}, as is one the Mac's sleep or a network loss stopped: never resumed.
     */
    private Optional<AskOutcome> stopUnlessSucceeded(JobContext context, Call call) {
        RunOutcome outcome = call.outcome();
        String code = outcome.reasonCode().orElse("UNKNOWN");
        String message = outcome.reasonMessage().orElse(code);
        if (call.timedOut()) {
            return Optional.of(AskOutcome.of(
                    JobStatus.FAILED,
                    "TIMED_OUT",
                    "the reply ran past " + settings.maxDuration() + " of run time (skeptic.ask.max-duration)"));
        }
        if (code.equals("RUNNER_CLOSED")) {
            return Optional.of(interrupted());
        }
        return switch (outcome.status()) {
            case SUCCEEDED -> Optional.empty();
            case CANCELLED -> Optional.of(stopped(context));
            case ABORTED, REFUSED -> Optional.of(AskOutcome.of(JobStatus.ABORTED, code, message));
            case BUDGET_EXCEEDED -> Optional.of(AskOutcome.of(JobStatus.BUDGET_EXCEEDED, code, message));
            case INTERRUPTED -> Optional.of(AskOutcome.of(JobStatus.INTERRUPTED, code, message));
            case FAILED -> Optional.of(AskOutcome.of(JobStatus.FAILED, code, message));
        };
    }

    /** The lesser of {@code skeptic.ask.budget-usd} and what remains under the PR head's cap. Empty when nothing does. */
    private Optional<BigDecimal> budget(JobContext context) {
        BigDecimal remaining = context.remainingBudget().orElse(settings.budgetUsd());
        BigDecimal budget = settings.budgetUsd().min(remaining).setScale(2, RoundingMode.DOWN);
        return budget.signum() > 0 ? Optional.of(budget) : Optional.empty();
    }

    private void stage(JobId job, String name) {
        ports.events().emit(job, "stage-started", name);
    }

    private static AskOutcome failed(String code, String reason) {
        return AskOutcome.of(JobStatus.FAILED, code, reason);
    }

    /** Cancelled by the user, or interrupted by the queue shutting down. */
    private static AskOutcome stopped(JobContext context) {
        return context.isShuttingDown()
                ? interrupted()
                : AskOutcome.of(JobStatus.CANCELLED, "CANCELLED", "cancelled by the user");
    }

    private static AskOutcome interrupted() {
        return AskOutcome.of(
                JobStatus.INTERRUPTED, "INTERRUPTED", "Skeptic stopped mid-reply. An ask is not resumed: ask again");
    }
}
