package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * How a handler ends a job other than by returning (SUCCEEDED) or by throwing anything else (FAILED). The handler
 * throws it inside a {@link JobOutcomeException} (DESIGN §5.2).
 *
 * @param status {@code NEEDS_ATTENTION}, {@code ABORTED}, {@code BUDGET_EXCEEDED} or {@code FAILED}
 * @param reason what the user reads, stored as the job's error
 */
public record JobOutcome(JobStatus status, String reason) {

    /** The statuses a handler may end a job with. */
    public static final Set<JobStatus> ENDINGS = Set.copyOf(
            EnumSet.of(JobStatus.NEEDS_ATTENTION, JobStatus.ABORTED, JobStatus.BUDGET_EXCEEDED, JobStatus.FAILED));

    public JobOutcome {
        if (!ENDINGS.contains(status)) {
            throw new IllegalArgumentException("a handler can't end a job as " + status);
        }
        if (reason.isBlank()) {
            throw new IllegalArgumentException("a job outcome needs a reason");
        }
    }

    public static JobOutcome needsAttention(String reason) {
        return new JobOutcome(JobStatus.NEEDS_ATTENTION, reason);
    }

    public static JobOutcome aborted(String reason) {
        return new JobOutcome(JobStatus.ABORTED, reason);
    }

    public static JobOutcome budgetExceeded(String reason) {
        return new JobOutcome(JobStatus.BUDGET_EXCEEDED, reason);
    }

    public static JobOutcome failed(String reason) {
        return new JobOutcome(JobStatus.FAILED, reason);
    }

    /** The kebab-case type of the job event that records a status, for example {@code budget-exceeded}. */
    public static String eventType(JobStatus status) {
        return status.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
