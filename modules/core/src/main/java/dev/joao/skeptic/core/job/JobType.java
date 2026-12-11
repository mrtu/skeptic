package dev.joao.skeptic.core.job;

/** Job types (DESIGN §5.1). */
public enum JobType {
    SYNC(false),
    ANALYSE(false),
    REVIEW(true),
    EXPORT(false),
    VERIFY(true),
    ASK(true),
    OVERLAY_APPLY(false),
    INDEX(false),
    /**
     * Moves a review to a rebase-only head with no AI: a {@code human pass} log entry, the linter and the byte-checked
     * promotion (UX §3.3, DESIGN §7.8 step 3).
     */
    CARRY_FORWARD(false),
    /**
     * An agent's explanation of a PR's impacted flows, one paragraph per story and a note per stage
     * ({@code docs/design/explain-mode.md} §7.1). Only ever started by the user, read-only, one per PR at a time.
     */
    EXPLAIN(true);

    private final boolean ai;

    JobType(boolean ai) {
        this.ai = ai;
    }

    /** AI jobs run on the single AI executor and count against the PR cost cap. */
    public boolean isAi() {
        return ai;
    }

    /** Jobs that write the review file and hold the per-PR writer lock. */
    public boolean writesReviewFile() {
        return this == REVIEW || this == EXPORT || this == CARRY_FORWARD;
    }
}
