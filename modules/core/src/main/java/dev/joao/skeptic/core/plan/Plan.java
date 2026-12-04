package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;

/**
 * The review plan for a PR head.
 *
 * @param signals PR-wide signals not tied to one unit
 * @param pendingDecisions the user's decisions since the last review, so the agent does not re-argue them
 */
public record Plan(
        PrNumber pr, CommitSha head, List<ReviewUnit> units, List<Signal> signals, List<String> pendingDecisions) {
    public Plan {
        units = List.copyOf(units);
        signals = List.copyOf(signals);
        pendingDecisions = List.copyOf(pendingDecisions);
    }
}
