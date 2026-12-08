package dev.joao.skeptic.core.code;

import java.util.List;

/**
 * The callers {@link CodeIntel#searchCallers} found.
 *
 * @param sites one call site per caller, by depth
 * @param truncated true when the search stopped at its result limit, so more callers exist than are listed. An
 *     incomplete list must never read as "no other callers" (DESIGN §9.4)
 */
public record CallerResult(List<CallSite> sites, boolean truncated) {
    public CallerResult {
        sites = List.copyOf(sites);
    }
}
