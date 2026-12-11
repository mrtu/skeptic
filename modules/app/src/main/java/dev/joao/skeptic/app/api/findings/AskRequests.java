package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.jobs.AskSubmitter;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.CostLedger;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Enqueued;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobRefusedException;
import dev.joao.skeptic.workflows.ask.AskHandler;
import dev.joao.skeptic.workflows.ask.AskParams;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Supplier;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/**
 * Enqueues an agent's reply on a finding thread, an {@code ASK} job (THR §2.1, §8), for the thread's Send and for
 * {@code POST /api/jobs}. A reply costs money, so it starts only from the user's own request, never by itself, at most
 * {@code skeptic.ask.budget-usd} and never more than the PR head's cap leaves.
 *
 * <p>Every limit is checked before the user's message is posted, so a refusal posts nothing: no {@code ASK} handler
 * ({@code NO_HANDLER}, 400), the pre-flight gate closed ({@code PREFLIGHT_NOT_PASSED}), nothing left under the cap of
 * the PR's latest synced head ({@code BUDGET_EXHAUSTED}), an ask of the finding queued or running ({@code
 * ASK_RUNNING}) or {@link JobQueue#MAX_ASKS_PER_PR} of the PR ({@code ASK_QUEUE_FULL}), each 409. The check, the post
 * and the submit are one step for this API, so two Sends can't both pass. The queue checks the last two again and its
 * refusal is answered with the same codes.
 */
@Component
public class AskRequests implements AskSubmitter, SmartInitializingSingleton {
    public static final String PREFLIGHT_NOT_PASSED = "PREFLIGHT_NOT_PASSED";
    public static final String BUDGET_EXHAUSTED = "BUDGET_EXHAUSTED";
    public static final String INVALID_PARAMS = "INVALID_PARAMS";

    private final JobQueue queue;
    private final JobHandlers handlers;
    private final AskGate gate;
    private final CostLedger ledger;
    private final PrSnapshots snapshots;
    private final SkepticProperties skeptic;

    public AskRequests(
            JobQueue queue,
            JobHandlers handlers,
            AskGate gate,
            CostLedger ledger,
            PrSnapshots snapshots,
            SkepticProperties skeptic) {
        this.queue = queue;
        this.handlers = handlers;
        this.gate = gate;
        this.ledger = ledger;
        this.snapshots = snapshots;
        this.skeptic = skeptic;
    }

    /** The head a reply is pinned to and charged to: the PR's latest synced head. */
    public Optional<CommitSha> head(PrNumber pr) {
        return snapshots.latest(pr).map(PrSnapshot::head);
    }

    /** What remains under the cost cap of the PR's latest synced head (THR §8), never below zero. */
    public BigDecimal remainingUsd(PrNumber pr) {
        String head = head(pr).map(CommitSha::hex).orElse("");
        return ledger.remainingBudget(
                        OptionalInt.of(pr.value()), head, skeptic.ask().budgetOrDefault())
                .max(BigDecimal.ZERO);
    }

    /**
     * Checks every limit, posts the user's message and enqueues the reply to it, as one step.
     *
     * @param post posts the message and returns its id. It is called only once every limit passed, and its refusal
     *     (an {@link ErrorResponseException}) leaves nothing enqueued
     * @return the job, and the id of the message it answers
     */
    public synchronized Asked ask(PrNumber pr, FindingKey finding, Supplier<String> post) {
        Optional<CommitSha> head = head(pr);
        check(pr, finding);
        String message = post.get();
        return new Asked(
                message,
                submit(request(pr, head, new AskParams(finding, message))).job());
    }

    /** The job enqueued, and the message it answers. */
    public record Asked(String message, Job job) {}

    /**
     * An {@code ASK} posted to {@code POST /api/jobs}: the same limits but the post, the params checked and written as
     * the thread's Send writes them, always pinned to the PR's latest synced head. A {@code head} the request names is
     * ignored (T5-2): the budget is checked against the latest head's cap, so the job is charged there too.
     */
    @Override
    public synchronized Enqueued submit(Optional<Integer> pr, Optional<String> head, String params) {
        if (handlers.handler(JobType.ASK).isEmpty()) {
            throw ApiProblems.noHandler(JobType.ASK);
        }
        if (pr.isEmpty()) {
            throw ApiProblems.badRequest("an ASK job needs pr");
        }
        AskParams ask = switch (AskParams.parse(params)) {
            case AskParams.Parsed.Valid valid -> valid.params();
            case AskParams.Parsed.Invalid invalid ->
                throw coded(HttpStatus.BAD_REQUEST, INVALID_PARAMS, invalid.reason());
        };
        PrNumber number = PrNumber.of(pr.get());
        check(number, ask.finding());
        return submit(request(number, head(number), ask));
    }

    /**
     * Seals the ask runs the previous process left running (T4-5), once every bean exists and before the queue starts
     * (JobsWiring starts it with the context's lifecycle): no ask runs yet, so a running one is one that process left.
     */
    @Override
    public void afterSingletonsInstantiated() {
        handlers.handler(JobType.ASK)
                .filter(AskHandler.class::isInstance)
                .map(AskHandler.class::cast)
                .ifPresent(AskHandler::sealLeftRuns);
    }

    private static EnqueueRequest request(PrNumber pr, Optional<CommitSha> head, AskParams params) {
        return new EnqueueRequest(
                JobType.ASK,
                OptionalInt.of(pr.value()),
                head.map(CommitSha::hex).orElse(""),
                params.toJson(),
                JobPriority.USER);
    }

    private Enqueued submit(EnqueueRequest request) {
        try {
            return queue.submit(request);
        } catch (JobRefusedException e) {
            throw refusal(e.code(), String.valueOf(e.getMessage()));
        }
    }

    /** Every limit but the thread's own, in the order the user can do something about them. */
    private void check(PrNumber pr, FindingKey finding) {
        if (handlers.handler(JobType.ASK).isEmpty()) {
            throw ApiProblems.noHandler(JobType.ASK);
        }
        Optional<String> closed = gate.refusal();
        if (closed.isPresent()) {
            throw refusal(PREFLIGHT_NOT_PASSED, "The pre-flight gate is closed, run it first: " + closed.get());
        }
        // Cents, as the job rounds what it may spend: less than one is nothing to reply with
        if (remainingUsd(pr).setScale(2, RoundingMode.DOWN).signum() <= 0) {
            throw refusal(
                    BUDGET_EXHAUSTED,
                    "Nothing remains under the cost cap of PR " + pr.value() + "'s latest head for a reply");
        }
        List<Job> asks = queue.list(JobFilter.forPr(pr.value())).stream()
                .filter(j -> j.type() == JobType.ASK && !j.status().isTerminal())
                .toList();
        if (asks.stream().anyMatch(j -> finding(j).filter(finding::equals).isPresent())) {
            throw refusal(JobQueue.ASK_RUNNING, "A reply on this finding is queued or running: wait for it");
        }
        if (asks.size() >= JobQueue.MAX_ASKS_PER_PR) {
            throw refusal(
                    JobQueue.ASK_QUEUE_FULL,
                    asks.size() + " replies on PR " + pr.value() + " are queued or running, the most at once");
        }
    }

    /** The finding an {@code ASK} job answers on, from its params. */
    public static Optional<FindingKey> finding(Job job) {
        return switch (AskParams.parse(job.params())) {
            case AskParams.Parsed.Valid valid -> Optional.of(valid.params().finding());
            case AskParams.Parsed.Invalid invalid -> Optional.empty();
        };
    }

    private static ErrorResponseException refusal(String code, String detail) {
        return WorkspaceProblems.refusal(code, detail, List.of(detail));
    }

    private static ErrorResponseException coded(HttpStatus status, String code, String detail) {
        ErrorResponseException problem = WorkspaceProblems.withErrors(status, detail, List.of(detail));
        problem.getBody().setProperty(ApiProblems.CODE, code);
        return problem;
    }
}
