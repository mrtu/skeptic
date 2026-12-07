package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import java.util.List;
import java.util.Optional;

/**
 * Persistent job queue with deduplication, priorities, executors and recovery (DESIGN §5).
 *
 * <p>Implementation: {@code JobQueueImpl}.
 */
public interface JobQueue extends AutoCloseable {

    /**
     * Enqueue a job. If a job with the same (type, PR, head SHA, params hash) is queued, running, or cancelled while
     * its handler still runs, returns that job. Otherwise creates a new one. Jobs that ended in any other way,
     * {@code NEEDS_ATTENTION}, {@code INTERRUPTED} and {@code BUDGET_EXCEEDED} included, don't block a new job.
     *
     * @return the job and whether it was created
     */
    Enqueued submit(EnqueueRequest request);

    /** {@link #submit} without saying whether the job is new. */
    default Job enqueue(EnqueueRequest request) {
        return submit(request).job();
    }

    /**
     * Find a job by id.
     */
    Optional<Job> findById(JobId id);

    /**
     * List jobs matching the filter.
     */
    List<Job> list(JobFilter filter);

    /** The newest {@code limit} jobs matching the filter, newest first (by creation time, then id). */
    List<Job> latest(JobFilter filter, int limit);

    /**
     * Cancel a running or queued job. The status moves to CANCELLED only from QUEUED or RUNNING, in one conditional
     * update, so a job that has just ended keeps its status. A running handler then sees
     * {@link JobContext#isCancelled()}.
     *
     * @return true if the job was cancelled, false if it was unknown or had already ended
     */
    boolean cancel(JobId id);

    /**
     * Resume a job that is in BUDGET_EXCEEDED state, if budget now permits. The job is queued again with the next
     * attempt number, and its handler runs again with the same job id.
     *
     * @return true if the job was re-queued, false otherwise
     */
    boolean resume(JobId id);

    /** The job's recorded stage results, in the order they were recorded. Empty for an unknown job. */
    List<StageResult> stages(JobId id);

    /**
     * Register a handler for a job type. Must be called before {@link #start()}.
     */
    void registerHandler(JobType type, JobHandler handler);

    /**
     * Start the executors. Jobs begin running.
     */
    void start();

    /**
     * Stop the workers: running jobs become INTERRUPTED, every running handler is cancelled through
     * {@link JobContext#isCancelled()}, and the call waits for the handlers to return. Handlers still running after
     * a grace period are interrupted.
     */
    @Override
    void close();
}
