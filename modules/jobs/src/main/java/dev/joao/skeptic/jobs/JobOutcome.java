package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * How a handler ends a job other than by returning (SUCCEEDED) or by throwing anything else (FAILED). The handler
 * throws it inside a {@link JobOutcomeException} (DESIGN §5.2).
 *
 * @param status {@code NEEDS_ATTENTION}, {@code ABORTED}, {@code BUDGET_EXCEEDED}, {@code FAILED}, or
 *     {@code INTERRUPTED} for an AI job stopped by the Mac's down time ({@link #PAUSED_BY_SLEEP},
 *     {@link #NETWORK_LOST}), which resumes
 * @param reason what the user reads, stored as the job's error
 */
public record JobOutcome(JobStatus status, String reason) {

    /** The statuses a handler may end a job with. */
    public static final Set<JobStatus> ENDINGS = Set.copyOf(EnumSet.of(
            JobStatus.NEEDS_ATTENTION,
            JobStatus.ABORTED,
            JobStatus.BUDGET_EXCEEDED,
            JobStatus.FAILED,
            JobStatus.INTERRUPTED));

    /**
     * The reason code of an AI job stopped because the Mac slept: its call failed or stalled across a sleep (JOB-2).
     * The job ends {@code INTERRUPTED} and resumes.
     */
    public static final String PAUSED_BY_SLEEP = "PAUSED_BY_SLEEP";

    /**
     * The reason code of an AI job stopped because the network dropped: a connection refused or reset, a DNS failure
     * (JOB-2). The job ends {@code INTERRUPTED} and resumes.
     */
    public static final String NETWORK_LOST = "NETWORK_LOST";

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

    /** {@code INTERRUPTED}: resumable, as for a job stopped by the Mac's sleep or a network loss. */
    public static JobOutcome interrupted(String reason) {
        return new JobOutcome(JobStatus.INTERRUPTED, reason);
    }

    /** Whether a job's error says the Mac's down time stopped it: it starts {@link #PAUSED_BY_SLEEP} or {@link #NETWORK_LOST}. */
    public static boolean byDowntime(String error) {
        return error.startsWith(PAUSED_BY_SLEEP) || error.startsWith(NETWORK_LOST);
    }

    /** The kebab-case type of the job event that records a status, for example {@code budget-exceeded}. */
    public static String eventType(JobStatus status) {
        return status.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
