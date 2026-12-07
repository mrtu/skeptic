package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.Job;
import java.util.Optional;

/**
 * Reads a job's row. {@link dev.joao.skeptic.jobs.JobHandler#handle} receives only the id and params, and the
 * review needs the job's PR and head (normally {@code JobQueue::findById}).
 */
@FunctionalInterface
public interface JobLookup {
    Optional<Job> find(JobId id);
}
