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
    INDEX(false);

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
        return this == REVIEW || this == EXPORT;
    }
}
