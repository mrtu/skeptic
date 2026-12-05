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
     * Enqueue a job. If a job with the same (type, PR, head SHA, params hash) already exists and is not terminal,
     * returns that job. Otherwise creates a new job.
     *
     * @return the enqueued or existing job
     */
    Job enqueue(EnqueueRequest request);

    /**
     * Find a job by id.
     */
    Optional<Job> findById(JobId id);

    /**
     * List jobs matching the filter.
     */
    List<Job> list(JobFilter filter);

    /**
     * Cancel a running or queued job. Cancelled jobs transition to CANCELLED. Running jobs set a flag
     * that handlers observe via {@link JobContext#isCancelled()}.
     *
     * @return true if the job was cancelled, false if it was already terminal
     */
    boolean cancel(JobId id);

    /**
     * Resume a job that is in BUDGET_EXCEEDED state, if budget now permits.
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
     * Stop the executors and wait for running jobs to finish or reach INTERRUPTED state.
     */
    @Override
    void close();
}
