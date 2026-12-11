package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;

/**
 * A curated overlay flow as a symbol-id path from an entry point ({@code docs/design/explain-mode.md} §7), for a
 * story's tree. None exist until the overlay reader gives them (OVL-3, OVL-4): the plan's stories are then built from
 * the index alone, with {@link dev.joao.skeptic.core.plan.StorySource#INDEX}.
 *
 * @param name the flow's name, the overlay's question. Untrusted: shown as text
 * @param entryPoint the entry point the flow starts from
 * @param steps the symbols below the entry point, from the top down
 * @param stale true when the flow's source hash or overlay commit is behind the head, so its steps are checked against
 *     the index and shown marked stale
 */
public record OverlayFlow(String name, EntryPointFact entryPoint, List<SymbolId> steps, boolean stale) {
    public OverlayFlow {
        steps = List.copyOf(steps);
    }
}
