package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Optional;

/**
 * How an {@code EXPLAIN} job ended (AI-9).
 *
 * @param code the reason code, such as {@code NO_EXPLANATION} or {@code TIMED_OUT}. Empty for an explanation that
 *     succeeded
 * @param reason what the job row and the {@code explain-outcome} event say, cut to {@link #REASON_LIMIT} characters.
 *     Skeptic's own words, never the model's
 */
public record ExplainOutcome(JobStatus status, Optional<String> code, String reason) {
    /** The longest reason kept, as for a review. */
    public static final int REASON_LIMIT = 2_048;

    public ExplainOutcome {
        if (reason.length() > REASON_LIMIT) {
            int end = REASON_LIMIT - 1;
            if (Character.isHighSurrogate(reason.charAt(end - 1))) {
                end--;
            }
            reason = reason.substring(0, end) + "…";
        }
    }

    public static ExplainOutcome explained() {
        return new ExplainOutcome(JobStatus.SUCCEEDED, Optional.empty(), "the agent explained the PR's flows");
    }

    public static ExplainOutcome of(JobStatus status, String code, String reason) {
        return new ExplainOutcome(status, Optional.of(code), reason);
    }

    /** {@code <code>: <reason>}, the job's error and the {@code explain-outcome} event's summary. */
    public String reasonText() {
        return code.map(c -> c + ": " + reason).orElse(reason);
    }

    /** {@code <status>: <code>: <reason>}. */
    public String describe() {
        return status + ": " + reasonText();
    }
}
