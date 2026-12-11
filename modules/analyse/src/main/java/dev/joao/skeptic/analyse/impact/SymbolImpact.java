package dev.joao.skeptic.analyse.impact;

import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The impact of one changed symbol (DESIGN §6.4).
 *
 * @param symbol the change, from ANA-1
 * @param searched the commit the call graph was searched at: the head, or the merge-base for a removed symbol, so a
 *     removed method's former callers are listed
 * @param callers callers breadth first up to {@link ImpactAnalyser#DEPTH} deep or the first entry point, each once at
 *     its smallest depth, with {@link CallSite#via()} for a dispatch caller
 * @param entryPoints one shortest path per entry point reached, test entry points left out (they are {@code tests})
 * @param callees direct callees in source order
 * @param added call edges from or to the symbol present at the head and not at the merge-base
 * @param removed call edges from or to the symbol present at the merge-base and not at the head
 * @param tests one shortest path per test entry point reaching the symbol
 * @param overlay the overlay's notes on the symbol, viewed at {@code searched}. Untrusted text
 * @param crossCutting present when the symbol is cross-cutting or runs under a cross-cutting symbol
 */
public record SymbolImpact(
        ChangedSymbol symbol,
        CommitSha searched,
        Answer<CallSite> callers,
        Answer<EntryPath> entryPoints,
        Answer<CallSite> callees,
        Answer<Edge> added,
        Answer<Edge> removed,
        Answer<EntryPath> tests,
        List<OverlayNote> overlay,
        Optional<CrossCuttingReach> crossCutting) {
    public SymbolImpact {
        overlay = List.copyOf(overlay);
        Objects.requireNonNull(crossCutting);
    }

    /** The symbol's id at the head, or at the merge-base for a removed symbol. */
    public SymbolId id() {
        return symbol.id();
    }

    /** How many distinct methods call the symbol directly, dispatch included: the risk formula's {@code callers}. */
    public int directCallers() {
        return (int) callers.items().stream()
                .filter(c -> c.depth() == 1)
                .map(CallSite::caller)
                .distinct()
                .count();
    }

    /** True when some test reaches the symbol. */
    public boolean tested() {
        return !tests.items().isEmpty();
    }

    /** True when a complete search found that no test reaches the symbol, never when the search could not tell. */
    public boolean knownUntested() {
        return tests.items().isEmpty() && tests.coverage().complete();
    }
}
