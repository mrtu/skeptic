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
     * Remaining budget for AI jobs, min of (type default, PR head cap remaining). Empty for deterministic jobs.
     */
    Optional<BigDecimal> remainingBudget();

    /**
     * Record cost and usage for AI jobs. Called once per job, at completion.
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
