package dev.joao.skeptic.core.code;

import java.util.List;

/**
 * The overrides {@link CodeIntel#searchOverrides} found.
 *
 * @param overrides what the symbol overrides, then its overrides, transitively
 * @param truncated true when the list was cut at the result limit, so more overrides exist than are listed
 */
public record OverrideResult(List<SymbolFact> overrides, boolean truncated) {
    public OverrideResult {
        overrides = List.copyOf(overrides);
    }
}
