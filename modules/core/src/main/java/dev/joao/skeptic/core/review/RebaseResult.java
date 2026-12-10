package dev.joao.skeptic.core.review;

import java.util.Optional;

/**
 * What {@code rebase_check.sh} decided about a new PR head against the head of the last review (UX §3.1, DESIGN §7.8
 * step 3).
 */
public enum RebaseResult {
    /** Exit 0: the heads are identical, or the new head is a rebase with the same changes. */
    REBASE_ONLY,
    /** Exit 1: the changes differ, so the review is stale. */
    SUBSTANTIVE,
    /** Exit 2: the check could not decide, for example because a commit is unreachable. */
    UNREACHABLE;

    /** The result for an exit code of {@code rebase_check.sh}, empty for any code it does not document. */
    public static Optional<RebaseResult> fromExitCode(int exitCode) {
        return switch (exitCode) {
            case 0 -> Optional.of(REBASE_ONLY);
            case 1 -> Optional.of(SUBSTANTIVE);
            case 2 -> Optional.of(UNREACHABLE);
            default -> Optional.empty();
        };
    }
}
