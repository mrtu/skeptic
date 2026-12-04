package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;

/**
 * Computes PR diffs.
 *
 * <p>Implementation: {@code git}. Fake: {@code InMemoryGit}. Contract: {@code GitContract}.
 */
public interface DiffSource {
    /**
     * The diff from {@code mergeBase(base, head)} to {@code head}.
     *
     * @throws IllegalArgumentException when either commit is unknown or they share no history
     */
    PrDiff diff(CommitSha base, CommitSha head);
}
