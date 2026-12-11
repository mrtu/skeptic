package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;

/**
 * The review plan for a PR head.
 *
 * @param units the review units in risk order, highest first
 * @param signals PR-wide signals not tied to one unit
 * @param pendingDecisions the user's decisions since the last review, so the agent does not re-argue them
 * @param stories the PR's flows for Explain mode, in reading order ({@code docs/design/explain-mode.md})
 * @param verdicts verifier verdicts on prior findings, empty until Phase 5
 */
public record Plan(
        PrNumber pr,
        CommitSha head,
        List<ReviewUnit> units,
        List<Signal> signals,
        List<String> pendingDecisions,
        List<Story> stories,
        List<VerifierVerdict> verdicts) {
    public Plan {
        units = List.copyOf(units);
        signals = List.copyOf(signals);
        pendingDecisions = List.copyOf(pendingDecisions);
        stories = List.copyOf(stories);
        verdicts = List.copyOf(verdicts);
    }

    /** A plan without stories or verdicts, as before Explain mode. */
    public Plan(
            PrNumber pr, CommitSha head, List<ReviewUnit> units, List<Signal> signals, List<String> pendingDecisions) {
        this(pr, head, units, signals, pendingDecisions, List.of(), List.of());
    }
}
