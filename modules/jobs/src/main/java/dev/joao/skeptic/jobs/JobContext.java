package dev.joao.skeptic.jobs;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

/**
 * Execution context passed to a {@link JobHandler}. Provides stage tracking, cancellation
 * and budget information.
 */
public interface JobContext {

    /**
     * Record a named stage as completed. A re-run skips completed stages.
     *
     * @param stage stage name
     * @param payload optional JSON payload to restore on resume
     */
    void completeStage(String stage, Optional<String> payload);

    default void completeStage(String stage) {
        completeStage(stage, Optional.empty());
    }

    /**
     * Resume data for a stage that was completed before this run.
     *
     * @return payload if the stage was completed, empty otherwise
     */
    Optional<String> resumeData(String stage);

    /**
     * Whether this stage was completed in a prior run. Deterministic handlers skip completed stages.
     */
    boolean isStageComplete(String stage);

    /**
     * Whether the job has been cancelled. Handlers should check this periodically and exit cleanly.
     */
    boolean isCancelled();

    /**
     * Whether the queue is shutting down. The queue marks the job {@code INTERRUPTED} and then cancels it, so
     * {@link #isCancelled()} is true too: this tells a shutdown from a user's cancel. Never true without
     * {@link #isCancelled()}.
     */
    default boolean isShuttingDown() {
        return false;
    }

    /**
     * Says the handler reached an outcome of its own: the work that outcome describes is done (a review's file was
     * promoted and merged, or it ended needs-attention). The job then ends with what the handler returns or throws
     * even if a shutdown marked it {@code INTERRUPTED} meanwhile, so it is not left resumable with nothing to resume
     * (F9-2). A user's cancel still wins. A handler that only stopped because of the shutdown doesn't call it.
     */
    default void outcomeReached() {}

    /**
     * Remaining budget for AI jobs, the PR head cap less what other jobs spent on that head, taken when the run
     * started. This job's own spend, from an earlier attempt or earlier in this run, is not subtracted, so the
     * handler subtracts it. Empty for deterministic jobs.
     */
    Optional<BigDecimal> remainingBudget();

    /**
     * Record cost and usage for AI jobs: the job's totals so far, across attempts, not a delta. Each call replaces
     * the previous totals and writes the cost to the PR's ledger at once, so the cost counts against the PR cap
     * however the job ends.
     */
    void recordCost(BigDecimal cost, int tokensIn, int tokensOut, int turns, Duration duration);

    /**
     * Session ID for AI jobs (the Claude session). Set by the AI runner.
     */
    void setSessionId(String sessionId);

    /**
     * Model and effort for AI jobs. Set by the AI runner.
     */
    void setModel(String model, String effort);

    /**
     * CLI version and skill hash for AI jobs. Set by the AI runner.
     */
    void setCliInfo(String cliVersion, String skillHash);
}
