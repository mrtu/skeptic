package dev.joao.skeptic.workflows.ask;

import dev.joao.skeptic.core.job.JobStatus;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * How an {@code ASK} job ended (THR-4).
 *
 * @param code the reason code, such as {@code NO_REPLY} or {@code BUDGET_EXCEEDED}. Empty for a reply that succeeded
 * @param reason what the job row and the {@code ask-outcome} event say, cut to {@link #REASON_LIMIT} characters. Never
 *     shown in the thread: the system message says only {@link #systemText()}
 */
public record AskOutcome(JobStatus status, Optional<String> code, String reason) {
    /** The longest reason kept, as for a review. */
    public static final int REASON_LIMIT = 2_048;

    /** What a reason code looks like. Anything else is shown as {@code UNKNOWN}. */
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    /** The system message of a turn that ended without a reply: the words of finding-threads §2.3. */
    public static final String NO_REPLY_TEXT = "The agent gave no reply.";

    public AskOutcome {
        reason = cut(reason);
    }

    public static AskOutcome replied() {
        return new AskOutcome(JobStatus.SUCCEEDED, Optional.empty(), "the agent replied");
    }

    public static AskOutcome of(JobStatus status, String code, String reason) {
        return new AskOutcome(status, Optional.of(code), reason);
    }

    /** {@code <code>: <reason>}, the job's error and the {@code ask-outcome} event's summary. */
    public String reasonText() {
        return code.map(c -> c + ": " + reason).orElse(reason);
    }

    /** {@code <status>: <code>: <reason>}. */
    public String describe() {
        return status + ": " + reasonText();
    }

    /**
     * The {@code SYSTEM} message that says how the turn ended, in Skeptic's own fixed words with the reason code, never
     * the model's or the runner's text (finding-threads §1). Empty for a reply that succeeded. At most 500 code points.
     */
    public Optional<String> systemText() {
        String shown = code.filter(c -> CODE.matcher(c).matches()).orElse("UNKNOWN");
        return switch (status) {
            case SUCCEEDED, QUEUED, RUNNING -> Optional.empty();
            case FAILED ->
                Optional.of(
                        shown.equals("NO_REPLY")
                                ? NO_REPLY_TEXT
                                : "The agent's reply failed (" + shown + "). Ask again to try once more.");
            case ABORTED ->
                Optional.of("Skeptic stopped the agent before it replied (" + shown
                        + "): a safety check of the run failed. Read anything it posted with care.");
            case BUDGET_EXCEEDED ->
                Optional.of(
                        shown.equals("NO_BUDGET")
                                ? "Nothing remains under this PR head's cost cap, so the agent was not asked (NO_BUDGET)."
                                : "The agent stopped at its budget for one reply (" + shown + ").");
            case CANCELLED -> Optional.of("The reply was cancelled (" + shown + ").");
            case INTERRUPTED ->
                Optional.of(
                        "The reply was interrupted (" + shown + ") and is not resumed. Ask again for a fresh reply.");
            case NEEDS_ATTENTION -> Optional.of("The agent's reply needs attention (" + shown + ").");
        };
    }

    static String cut(String text) {
        if (text.length() <= REASON_LIMIT) {
            return text;
        }
        int end = REASON_LIMIT - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }
}
