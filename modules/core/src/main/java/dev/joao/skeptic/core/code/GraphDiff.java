package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.Set;

/**
 * Call graph edges present at head and not at base, and the reverse.
 *
 * @param truncated true when the diff stopped at a limit, so more edges may have changed than are listed
 * @param notReady the commits of the two whose index is not {@code READY}. When any is, both sets are empty and
 *     say nothing about what changed
 */
public record GraphDiff(Set<Edge> added, Set<Edge> removed, boolean truncated, Set<CommitSha> notReady) {
    public GraphDiff {
        added = Set.copyOf(added);
        removed = Set.copyOf(removed);
        notReady = Set.copyOf(notReady);
    }

    /** A complete diff of two ready commits. */
    public GraphDiff(Set<Edge> added, Set<Edge> removed) {
        this(added, removed, false, Set.of());
    }

    /** True when both commits are indexed and nothing was cut, so the sets are the whole change. */
    public boolean complete() {
        return !truncated && notReady.isEmpty();
    }
}
