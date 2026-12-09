package dev.joao.skeptic.core.code;

import java.util.List;

/**
 * The callees {@link CodeIntel#searchCallees} found.
 *
 * @param sites direct callees in source order
 * @param truncated true when the list was cut at the result limit, so the symbol makes more calls than are listed
 */
public record CalleeResult(List<CallSite> sites, boolean truncated) {
    public CalleeResult {
        sites = List.copyOf(sites);
    }
}
