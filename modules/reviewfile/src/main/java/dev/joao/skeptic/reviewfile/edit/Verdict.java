package dev.joao.skeptic.reviewfile.edit;

/** The three verdicts {@code review_lint.py} accepts (R006), with the text the review file uses. */
public enum Verdict {
    APPROVE("Approve"),
    REQUEST_CHANGES("Request Changes"),
    NEEDS_DISCUSSION("Needs Discussion");

    private final String label;

    Verdict(String label) {
        this.label = label;
    }

    /** The text in the file, for example {@code Request Changes}. */
    public String label() {
        return label;
    }
}
