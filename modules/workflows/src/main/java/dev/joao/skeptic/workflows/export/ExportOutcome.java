package dev.joao.skeptic.workflows.export;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Locale;

/**
 * How an export ended (DESIGN §5.2).
 *
 * @param status {@code SUCCEEDED}, {@code NEEDS_ATTENTION}, {@code FAILED} or {@code CANCELLED}
 * @param code a stable code: {@code EXPORTED} and {@code NOTHING_PENDING} on success, else one of the codes in
 *     {@code modules/workflows/README.md}
 * @param reason a message for the user, cut to {@link #REASON_LIMIT} characters: it reaches the job's error column and
 *     the event stream
 */
public record ExportOutcome(JobStatus status, String code, String reason) {

    /** The longest reason kept. Lint output can be megabytes. */
    public static final int REASON_LIMIT = 2 * 1024;

    public ExportOutcome {
        if (code.isBlank()) {
            throw new IllegalArgumentException("an export outcome needs a code");
        }
        reason = cut(reason, REASON_LIMIT);
    }

    public static ExportOutcome succeeded(String code, String reason) {
        return new ExportOutcome(JobStatus.SUCCEEDED, code, reason);
    }

    public static ExportOutcome needsAttention(String code, String reason) {
        return new ExportOutcome(JobStatus.NEEDS_ATTENTION, code, reason);
    }

    public static ExportOutcome failed(String code, String reason) {
        return new ExportOutcome(JobStatus.FAILED, code, reason);
    }

    /** For example {@code LINT_FAILED: R022 ...}: the job's error. */
    public String reasonText() {
        return code + ": " + reason;
    }

    /** For example {@code needs-attention: LINT_FAILED: ...}, the text of the {@code export-outcome} event. */
    public String describe() {
        return status.name().toLowerCase(Locale.ROOT).replace('_', '-') + ": " + reasonText();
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
