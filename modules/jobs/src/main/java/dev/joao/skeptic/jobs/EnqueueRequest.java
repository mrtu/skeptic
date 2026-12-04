package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobType;
import java.util.OptionalInt;

/**
 * Request to enqueue a job. Deduplication is on (type, PR, head SHA, params hash).
 *
 * @param params JSON parameters, type-specific, used for deduplication hash
 */
public record EnqueueRequest(JobType type, OptionalInt prNumber, String headSha, String params, JobPriority priority) {}
