package dev.joao.skeptic.reviewfile.edit;

/**
 * The kind of a Review log entry, as written in its heading. {@code human pass} is the kind Skeptic's
 * export writes (DESIGN §7.8). {@code review_lint.py} accepts it once skill edit 2 (SKL-2) lands, with the
 * same row rules as {@code re-review}.
 */
public enum LogEntryKind {
    INITIAL_REVIEW("initial review"),
    RE_REVIEW("re-review"),
    HUMAN_PASS("human pass");

    private final String label;

    LogEntryKind(String label) {
        this.label = label;
    }

    /** The text in the log entry heading, for example {@code re-review}. */
    public String label() {
        return label;
    }
}
