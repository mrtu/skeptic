package dev.joao.skeptic.workflows.carry;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Locale;

/**
 * How a carry forward ended: the job's status, a reason code and the reason, cut to {@value #REASON_LIMIT} characters.
 */
public record CarryOutcome(JobStatus status, String code, String reason) {
    /** The longest reason kept. Lint output can be megabytes. */
    public static final int REASON_LIMIT = 2 * 1024;

    public CarryOutcome {
        if (code.isBlank()) {
            throw new IllegalArgumentException("a carry outcome needs a code");
        }
        reason = cut(reason, REASON_LIMIT);
    }

    public static CarryOutcome succeeded(String code, String reason) {
        return new CarryOutcome(JobStatus.SUCCEEDED, code, reason);
    }

    public static CarryOutcome needsAttention(String code, String reason) {
        return new CarryOutcome(JobStatus.NEEDS_ATTENTION, code, reason);
    }

    public static CarryOutcome failed(String code, String reason) {
        return new CarryOutcome(JobStatus.FAILED, code, reason);
    }

    /**
     * The same ending with {@code note} after the reason. A reason at the limit is cut to make room, so the note is
     * never the part lost.
     */
    public CarryOutcome withNote(String note) {
        String kept = reason.length() + note.length() <= REASON_LIMIT
                ? reason
                : cut(reason, Math.max(1, REASON_LIMIT - note.length() - 40));
        return new CarryOutcome(status, code, kept + note);
    }

    /** For example {@code NOT_REBASE_ONLY: ...}: the job's error. */
    public String reasonText() {
        return code + ": " + reason;
    }

    /** For example {@code failed: NO_VERDICT: ...}, the text of the {@code carry-outcome} event. */
    public String describe() {
        return status.name().toLowerCase(Locale.ROOT).replace('_', '-') + ": " + reasonText();
    }

    static String cut(String text, int limit) {
        if (text.length() <= limit) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(limit - 1)) ? limit - 1 : limit;
        return text.substring(0, end) + " [" + (text.length() - end) + " more characters cut]";
    }
}
