package dev.joao.skeptic.jobs;

/**
 * What {@link JobQueue#submit} did.
 *
 * @param job the new job, or the identical live job returned instead
 * @param created true when the job is new, false when an identical job was queued, running or still cancelling
 */
public record Enqueued(Job job, boolean created) {}
