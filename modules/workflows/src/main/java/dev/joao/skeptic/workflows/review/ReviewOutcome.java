package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Locale;
import java.util.Optional;

/**
 * How a review job ended (DESIGN §5.2).
 *
 * @param status {@code SUCCEEDED}, {@code NEEDS_ATTENTION}, {@code ABORTED}, {@code BUDGET_EXCEEDED},
 *     {@code CANCELLED} or {@code FAILED}
 * @param reasonCode a stable code such as {@code HEAD_MISMATCH}, {@code LINT_FAILED}, {@code PROMOTION_CONFLICT}, or
 *     the runner's code ({@code MCP_NOT_CONNECTED}, {@code SANDBOX_INACTIVE}...). Empty on success
 * @param reason a message for the user. Empty on success
 */
public record ReviewOutcome(JobStatus status, Optional<String> reasonCode, Optional<String> reason) {

    public static ReviewOutcome succeeded() {
        return new ReviewOutcome(JobStatus.SUCCEEDED, Optional.empty(), Optional.empty());
    }

    public static ReviewOutcome of(JobStatus status, String code, String reason) {
        return new ReviewOutcome(status, Optional.of(code), Optional.of(reason));
    }

    /** For example {@code needs-attention: HEAD_MISMATCH: ...}, the text the job's error column gets. */
    public String describe() {
        String name = status.name().toLowerCase(Locale.ROOT).replace('_', '-');
        return reasonCode.map(c -> name + ": " + c + ": " + reason.orElse("")).orElse(name);
    }
}
