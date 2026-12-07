package dev.joao.skeptic.workflows.review;

/**
 * Thrown by {@link ReviewHandler#handle} when a review ends in any state but {@code SUCCEEDED} or {@code CANCELLED}.
 *
 * <p>A {@link dev.joao.skeptic.jobs.JobHandler} can only return or throw, and the queue records every throw as
 * {@code FAILED}. Until the jobs module lets a handler report {@code NEEDS_ATTENTION}, {@code ABORTED} or
 * {@code BUDGET_EXCEEDED} (contract change requested by WF-2), the real state is in this exception, in the job's
 * error text ({@link ReviewOutcome#describe()}) and in {@code review_run.status}.
 */
public final class ReviewOutcomeException extends Exception {
    private static final long serialVersionUID = 1L;

    private final transient ReviewOutcome outcome;

    public ReviewOutcomeException(ReviewOutcome outcome) {
        super(outcome.describe());
        this.outcome = outcome;
    }

    public ReviewOutcome outcome() {
        return outcome;
    }
}
