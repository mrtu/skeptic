package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import java.time.Instant;
import java.util.Set;

/**
 * A stored plan with how it was built.
 *
 * @param plan the plan: units in risk order with their bundles, PR-wide signals, pending decisions and stories
 * @param mergeBase the merge-base it was analysed against
 * @param baseIndex the merge-base's index when it was built
 * @param headIndex the head's index when it was built
 * @param job the analyse job that built it
 * @param analysedAt when it was stored
 * @param filesWithoutSymbols the ids of the units holding a Java file whose symbols the index could not tell (a file
 *     it skipped), so the unit lists the file rather than its changed symbols. Every unit counts as such when the
 *     plan was built without the index ({@link #symbolsKnown})
 */
public record AnalysedPlan(
        Plan plan,
        CommitSha mergeBase,
        IndexAvailability baseIndex,
        IndexAvailability headIndex,
        JobId job,
        Instant analysedAt,
        Set<String> filesWithoutSymbols) {
    public AnalysedPlan {
        filesWithoutSymbols = Set.copyOf(filesWithoutSymbols);
    }

    /** A plan whose units all know their symbols, or that was built without the index. */
    public AnalysedPlan(
            Plan plan,
            CommitSha mergeBase,
            IndexAvailability baseIndex,
            IndexAvailability headIndex,
            JobId job,
            Instant analysedAt) {
        this(plan, mergeBase, baseIndex, headIndex, job, analysedAt, Set.of());
    }

    /**
     * False when a side's index was not ready, so the plan was built from the diff and text alone: its units list files
     * rather than symbols, and its callers, entry points and tests are unknown, not absent.
     */
    public boolean indexAvailable() {
        return baseIndex == IndexAvailability.READY && headIndex == IndexAvailability.READY;
    }

    /**
     * Whether a unit's changed symbols are known (UI-8): false for every unit of a plan built without the index, and for
     * a unit holding a Java file the index skipped. The structured form of ANA-2's "symbols unknown" bundle note.
     */
    public boolean symbolsKnown(ReviewUnit unit) {
        return indexAvailable() && !filesWithoutSymbols.contains(unit.id());
    }
}
