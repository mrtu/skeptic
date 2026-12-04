package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.Map;

/**
 * The state of the index for one commit.
 *
 * @param resolutionRate share of call sites with a netspring receiver whose target resolved, 0 to 1
 * @param unresolvedTypes count of unresolved call sites per package prefix
 */
public record IndexStatus(
        CommitSha commit, State state, int files, double resolutionRate, Map<String, Integer> unresolvedTypes) {
    public IndexStatus {
        unresolvedTypes = Map.copyOf(unresolvedTypes);
    }

    public enum State {
        INDEXING,
        READY,
        FAILED
    }
}
