package dev.joao.skeptic.ai.runner;

/** How a {@code claude} call ended. Maps onto the job states of DESIGN §5.2. */
public enum RunStatus {
    /** Exit 0 with a successful {@code result}. */
    SUCCEEDED,
    /** {@code claude} failed: a non-zero exit, an error result or no result at all. Retryable. */
    FAILED,
    /** A start-up assertion or the sandbox canary failed. The process tree was terminated. */
    ABORTED,
    /** Cancelled by the caller. The process tree was terminated. */
    CANCELLED,
    /** {@code --max-budget-usd} was reached, or the streamed cost passed the cap. Resumable. */
    BUDGET_EXCEEDED,
    /**
     * The call failed or stalled because the Mac slept ({@code PAUSED_BY_SLEEP}) or the network dropped
     * ({@code NETWORK_LOST}), JOB-2. Its session resumes. Never a failure of the review itself.
     */
    INTERRUPTED,
    /** Not started: the pre-flight canary has not passed for this CLI version and settings template. */
    REFUSED
}
