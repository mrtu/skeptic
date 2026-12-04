package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Filter for listing jobs.
 */
public record JobFilter(OptionalInt prNumber, Optional<JobStatus> status) {

    public static JobFilter all() {
        return new JobFilter(OptionalInt.empty(), Optional.empty());
    }

    public static JobFilter forPr(int prNumber) {
        return new JobFilter(OptionalInt.of(prNumber), Optional.empty());
    }

    public static JobFilter byStatus(JobStatus status) {
        return new JobFilter(OptionalInt.empty(), Optional.of(status));
    }
}
