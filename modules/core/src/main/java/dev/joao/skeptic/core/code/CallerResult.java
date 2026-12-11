package dev.joao.skeptic.core.code;

import java.util.List;
import java.util.Optional;

/**
 * The callers {@link CodeIntel#searchCallers} found.
 *
 * @param sites one call site per caller, by depth
 * @param truncated true when the search stopped at its result limit, so more callers exist than are listed. An
 *     incomplete list must never read as "no other callers" (DESIGN §9.4)
 * @param crossCutting present when the symbol itself is cross-cutting: its callers are listed as for any symbol, but
 *     they are mostly the wiring that registers it, and a change to it applies to every entry point the marker counts
 */
public record CallerResult(List<CallSite> sites, boolean truncated, Optional<CrossCutting> crossCutting) {
    public CallerResult {
        sites = List.copyOf(sites);
    }

    /** Callers of a symbol that is not cross-cutting. */
    public CallerResult(List<CallSite> sites, boolean truncated) {
        this(sites, truncated, Optional.empty());
    }
}
