package dev.joao.skeptic.core.job;

/** Job states (DESIGN §5.2). */
public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    NEEDS_ATTENTION,
    ABORTED,
    CANCELLED,
    INTERRUPTED,
    BUDGET_EXCEEDED;

    public boolean isTerminal() {
        return this != QUEUED && this != RUNNING;
    }
}
