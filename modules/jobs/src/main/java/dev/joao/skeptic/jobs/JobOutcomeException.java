package dev.joao.skeptic.jobs;

/**
 * Thrown by {@link JobHandler#handle} to end the job with {@link #outcome()}'s status and reason instead of
 * {@code FAILED}. Cost recorded through {@link JobContext#recordCost} is in the ledger whatever the outcome.
 */
public class JobOutcomeException extends Exception {
    private static final long serialVersionUID = 1L;

    private final transient JobOutcome outcome;

    public JobOutcomeException(JobOutcome outcome) {
        super(outcome.reason());
        this.outcome = outcome;
    }

    public JobOutcome outcome() {
        return outcome;
    }
}
