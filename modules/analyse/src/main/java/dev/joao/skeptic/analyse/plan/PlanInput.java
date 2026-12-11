package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.signals.SignalReport;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import java.util.List;

/**
 * What a plan is built from: the earlier stages' results for one PR head.
 *
 * @param scope the review: PR, base and head
 * @param diff the PR's three-dot diff
 * @param changes ANA-1's change set of the diff
 * @param impact the impact of the change set's symbols
 * @param signals ANA-3's signals
 * @param git the commits' files, for the code around each change
 * @param findings the PR's findings, for the user's pending decisions
 * @param overlayFlows curated overlay flows, empty until the overlay gives them (OVL-3, OVL-4)
 */
public record PlanInput(
        ReviewScope scope,
        PrDiff diff,
        ChangeSet changes,
        ImpactReport impact,
        SignalReport signals,
        GitObjects git,
        FindingQuery findings,
        List<OverlayFlow> overlayFlows) {
    public PlanInput {
        overlayFlows = List.copyOf(overlayFlows);
        if (!scope.head().equals(diff.head())
                || !changes.head().equals(diff.head())
                || !changes.base().equals(diff.mergeBase())
                || !impact.head().equals(diff.head())
                || !impact.base().equals(diff.mergeBase())) {
            throw new IllegalArgumentException("the scope, the diff, the changes and the impact are not of one commit");
        }
    }

    /** The input without overlay flows. */
    public PlanInput(
            ReviewScope scope,
            PrDiff diff,
            ChangeSet changes,
            ImpactReport impact,
            SignalReport signals,
            GitObjects git,
            FindingQuery findings) {
        this(scope, diff, changes, impact, signals, git, findings, List.of());
    }
}
