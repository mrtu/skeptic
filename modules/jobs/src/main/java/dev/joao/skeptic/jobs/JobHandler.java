package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobId;
import java.util.List;

/**
 * Pluggable handler for one job type. Registered by {@link JobQueue#registerHandler}.
 * Implementations live in the workflows module.
 */
public interface JobHandler {

    /**
     * Run the job. Throws on failure.
     *
     * @param job the job to run
     * @param params parsed parameters
     * @param context execution context with stage tracking and cancellation
     */
    void handle(JobId job, String params, JobContext context) throws Exception;

    /**
     * Deterministic jobs can be resumed from their first incomplete stage after a restart.
     * AI jobs are not resumed.
     */
    boolean isDeterministic();

    /**
     * Stages this handler may record. Used for recovery. Empty for AI jobs and simple deterministic jobs.
     */
    default List<String> stages() {
        return List.of();
    }

    /**
     * The job ended for good without its handler running: it was cancelled while queued, a resumed job included.
     * The handler cleans up what an earlier attempt left, such as a review's live drafts. A job cancelled while
     * its handler runs is not abandoned: the handler sees the cancel and ends it itself.
     *
     * <p>Called once, on the cancelling thread, after the cancel is committed. An exception is logged and the
     * job stays cancelled.
     */
    default void abandoned(JobId job) {}
}
