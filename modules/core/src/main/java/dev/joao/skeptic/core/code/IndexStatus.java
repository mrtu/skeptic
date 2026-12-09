package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.Map;

/**
 * The state of the index for one commit.
 *
 * @param resolutionRate share of call sites with a netspring receiver whose target resolved, 0 to 1
 * @param unresolvedTypes count of unresolved call sites per package prefix
 * @param skippedUnits source files whose extraction failed, so their declarations and the calls made from them are
 *     missing although the commit is {@code READY}
 * @param run identifies the index run the facts come from. A re-index of the commit has another, so a cache checked
 *     against the status is never stale. 0 when the source has no run to name
 */
public record IndexStatus(
        CommitSha commit,
        State state,
        int files,
        double resolutionRate,
        Map<String, Integer> unresolvedTypes,
        int skippedUnits,
        long run) {
    public IndexStatus {
        unresolvedTypes = Map.copyOf(unresolvedTypes);
        if (skippedUnits < 0) {
            throw new IllegalArgumentException("skippedUnits must not be negative: " + skippedUnits);
        }
    }

    /** A status with no skipped units and no run. */
    public IndexStatus(
            CommitSha commit, State state, int files, double resolutionRate, Map<String, Integer> unresolvedTypes) {
        this(commit, state, files, resolutionRate, unresolvedTypes, 0, 0);
    }

    public enum State {
        INDEXING,
        READY,
        FAILED
    }
}
