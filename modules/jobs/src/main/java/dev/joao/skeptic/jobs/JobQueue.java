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

    /** The problem code of an {@code ASK} refused because one on the same finding is queued or running. */
    String ASK_RUNNING = "ASK_RUNNING";

    /** The problem code of an {@code ASK} refused because {@link #MAX_ASKS_PER_PR} of its PR are queued or running. */
    String ASK_QUEUE_FULL = "ASK_QUEUE_FULL";

    /** The most {@code ASK} jobs of one PR queued or running at once (finding-threads §1). */
    int MAX_ASKS_PER_PR = 3;

    /** The problem code of an {@code EXPLAIN} refused because one of the same PR is queued or running (AI-9). */
    String EXPLAIN_RUNNING = "EXPLAIN_RUNNING";

    /**
     * Enqueue a job. If a job with the same (type, PR, head SHA, params hash) is queued or running, returns that job.
     * Otherwise creates a new one. Jobs that ended, {@code CANCELLED}, {@code NEEDS_ATTENTION}, {@code INTERRUPTED}
     * and {@code BUDGET_EXCEEDED} included, don't block a new job. A new job identical to a cancelled one whose
     * handler still runs waits in the queue until that handler returns.
     *
     * <p>An {@code ASK} that is not a duplicate is refused when another {@code ASK} on the same finding (its params'
     * {@code finding}) is queued or running ({@link #ASK_RUNNING}), or when {@link #MAX_ASKS_PER_PR} of its PR are
     * ({@link #ASK_QUEUE_FULL}).
     *
     * <p>An {@code EXPLAIN} that is not a duplicate is refused when another {@code EXPLAIN} of the same PR is queued or
     * running ({@link #EXPLAIN_RUNNING}): one explanation per PR at a time (AI-9).
     *
     * @return the job and whether it was created
     * @throws JobRefusedException when an {@code ASK} or an {@code EXPLAIN} is refused, storing nothing
     */
    Enqueued submit(EnqueueRequest request);

    /**
     * {@link #submit}, with {@code bind} given the new job's id in the transaction that stores the job, before any
     * worker can see it: what {@code bind} writes to {@code skeptic.db} commits with the job, and its exception stores
     * neither. Not called for a duplicate, which is returned as {@link #submit} returns it. For a job that must find a
     * row bound to it when it runs, such as an {@code EXPLAIN} and its request (AI-9).
     *
     * <p>The default refuses: a queue written before this method can't bind atomically.
     *
     * @throws UnsupportedOperationException when this queue can't bind in the job's transaction
     */
    default Enqueued submit(EnqueueRequest request, java.util.function.Consumer<JobId> bind) {
        throw new UnsupportedOperationException("this queue can't bind a job atomically");
    }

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
     * Resume a {@code BUDGET_EXCEEDED} job, or an AI job left {@code INTERRUPTED} by a shutdown, when at least 1 USD
     * remains under the PR head's cap. The job is queued again with the next attempt number, and its handler runs
     * again with the same job id. Refused while the job's handler still runs, and always for an {@code ASK} or an
     * {@code EXPLAIN}: each is a fresh session, so the user asks again instead (finding-threads §2.2).
     *
     * @return true if the job was re-queued, false otherwise
     */
    boolean resume(JobId id);

    /** The code a dismissed job's error starts with. */
    String DISMISSED = "DISMISSED";

    /**
     * Dismisses a stopped job, {@code BUDGET_EXCEEDED} or {@code INTERRUPTED}, so it can no longer be resumed (wave
     * M2c review, F13-5): it ends {@code CANCELLED} with the error {@code DISMISSED: <reason>} and a {@code dismissed}
     * event, and its handler's {@link JobHandler#abandoned} cleans up what the stopped attempt left, as for a job
     * cancelled while queued. Refused while the job's handler still runs.
     *
     * @return true if the job was dismissed, false if it was unknown, not stopped or running again
     */
    default boolean dismiss(JobId id, String reason) {
        throw new UnsupportedOperationException("this queue does not dismiss jobs");
    }

    /**
     * Settles the status of a job that ended, when what happened after its end decides it (wave 4 review, F9-3): a
     * review whose promoted file was merged at the next start succeeded after all. Only from an ended status to an
     * ended status, with a {@code settled} event that names both, and {@code reason} as the job's error. Refused while
     * the job's handler still runs. Before {@link #start()} a {@code RUNNING} row is one a previous process left, and
     * is settled too (its end is now), so the start-up's decision is not turned {@code INTERRUPTED} by the recovery
     * (wave M3 review, F16-2).
     *
     * @return true if the job's status was settled, false if it was unknown, not ended or {@code to} is not an ending
     */
    default boolean settle(JobId id, dev.joao.skeptic.core.job.JobStatus to, String reason) {
        throw new UnsupportedOperationException("this queue does not settle jobs");
    }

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
     * {@link JobContext#isCancelled()} with {@link JobContext#isShuttingDown()} set, and the call waits for the handlers to return. Handlers still running after
     * a grace period are interrupted.
     */
    @Override
    void close();
}
