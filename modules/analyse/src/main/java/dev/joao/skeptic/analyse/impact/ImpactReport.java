package dev.joao.skeptic.analyse.impact;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * The impact of a PR's changed symbols.
 *
 * @param base the merge-base
 * @param head the PR head
 * @param baseIndex the merge-base's index, read in the impact's snapshot
 * @param headIndex the head's index, read in the impact's snapshot
 * @param symbolsAvailable false when the change set lists no symbols because a side was not indexed when it was
 *     computed: {@code impacts} is then empty, and that never means "no symbol changed"
 * @param impacts one per changed symbol, in the change set's order
 * @param notes what limited the impact as a whole, such as symbols past the most searched
 */
public record ImpactReport(
        CommitSha base,
        CommitSha head,
        IndexAvailability baseIndex,
        IndexAvailability headIndex,
        boolean symbolsAvailable,
        List<SymbolImpact> impacts,
        List<String> notes) {
    public ImpactReport {
        impacts = List.copyOf(impacts);
        notes = List.copyOf(notes);
    }

    /** The impact of a symbol by its head id, or its merge-base id. */
    public Optional<SymbolImpact> of(SymbolId id) {
        return impacts.stream()
                .filter(i -> i.symbol().headId().equals(Optional.of(id))
                        || i.symbol().baseId().equals(Optional.of(id)))
                .findFirst();
    }
}
