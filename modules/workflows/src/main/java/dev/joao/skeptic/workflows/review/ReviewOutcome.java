package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Locale;
import java.util.Optional;

/**
 * How a review job ended (DESIGN §5.2).
 *
 * @param status {@code SUCCEEDED}, {@code NEEDS_ATTENTION}, {@code ABORTED}, {@code BUDGET_EXCEEDED},
 *     {@code CANCELLED}, {@code INTERRUPTED} or {@code FAILED}
 * @param reasonCode a stable code such as {@code HEAD_MISMATCH}, {@code LINT_FAILED}, {@code PROMOTION_CONFLICT}, or
 *     the runner's code ({@code MCP_NOT_CONNECTED}, {@code SANDBOX_INACTIVE}...). Empty on success
 * @param reason a message for the user, cut to {@link #REASON_LIMIT} characters: it reaches the job's error column
 *     and the event stream. Empty on success
 * @param export how the review's own export of the pending edits ended (DESIGN §7.8 step 2), as its
 *     {@code export-outcome} event says, or why it was skipped: the {@code review-outcome} event carries it, so the
 *     job's outcome names an edit that lapsed in it (wave M2c review, F13-2). Empty when no export was tried
 */
public record ReviewOutcome(
        JobStatus status, Optional<String> reasonCode, Optional<String> reason, Optional<String> export) {

    /** The longest reason kept. Lint output and parse problems can be megabytes. */
    public static final int REASON_LIMIT = 2 * 1024;

    public ReviewOutcome {
        reason = reason.map(r -> cut(r, REASON_LIMIT));
        export = export.map(e -> cut(e, REASON_LIMIT));
    }

    /** An outcome with no export. */
    public ReviewOutcome(JobStatus status, Optional<String> reasonCode, Optional<String> reason) {
        this(status, reasonCode, reason, Optional.empty());
    }

    /** This outcome, carrying how the review's export ended. */
    public ReviewOutcome withExport(Optional<String> export) {
        return new ReviewOutcome(status, reasonCode, reason, export);
    }

    public static ReviewOutcome succeeded() {
        return new ReviewOutcome(JobStatus.SUCCEEDED, Optional.empty(), Optional.empty());
    }

    public static ReviewOutcome of(JobStatus status, String code, String reason) {
        return new ReviewOutcome(status, Optional.of(code), Optional.of(reason));
    }

    /** For example {@code HEAD_MISMATCH: the review file names...}: the reason the job's error column gets. */
    public String reasonText() {
        return reasonCode.map(c -> c + ": " + reason.orElse("")).orElse(describe());
    }

    /**
     * For example {@code needs-attention: HEAD_MISMATCH: ...}, the text of the {@code review-outcome} event, then
     * {@code | export before the review: succeeded: EXPORTED: ...} when the review exported first.
     */
    public String describe() {
        String name = status.name().toLowerCase(Locale.ROOT).replace('_', '-');
        String own =
                reasonCode.map(c -> name + ": " + c + ": " + reason.orElse("")).orElse(name);
        return own + export.map(e -> " | export before the review: " + e).orElse("");
    }

    /** {@code text} if it has at most {@code limit} characters, else its start and a note of how much was cut. */
    static String cut(String text, int limit) {
        if (text.length() <= limit) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end) + " [" + (text.length() - end) + " more characters cut]";
    }
}
