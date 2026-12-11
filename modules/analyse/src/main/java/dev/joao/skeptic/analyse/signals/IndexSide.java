package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.model.CommitSha;

/**
 * One side of the diff and its index.
 *
 * @param commit the merge-base or the head
 * @param availability whether the index can answer for the commit. A detector reads {@code facts} and {@code intel}
 *     only for a side that is {@link IndexAvailability#READY}
 * @param facts the index's facts, read in the run's snapshot
 * @param intel the queries over {@code facts}, in the same snapshot
 */
public record IndexSide(CommitSha commit, IndexAvailability availability, CodeFacts facts, CodeIntel intel) {
    /** True when the index can answer for the commit. */
    public boolean ready() {
        return availability == IndexAvailability.READY;
    }
}
