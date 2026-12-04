package dev.joao.skeptic.core.code;

import dev.joao.skeptic.core.model.SymbolId;
import java.util.Map;

/**
 * An entry point at one commit.
 *
 * @param symbol the method that runs when the entry point fires (the resolver, handler or test)
 * @param displayName e.g. {@code GraphQL mutation updateExperiment} or {@code POST /api/experiments}
 * @param crossCutting true for wrappers, filters and error handlers that apply to many entry points
 * @param detail kind-specific values, e.g. {@code field}, {@code type}, {@code verb}, {@code path}, {@code via}
 */
public record EntryPointFact(
        SymbolId symbol, EntryPointKind kind, String displayName, boolean crossCutting, Map<String, String> detail) {
    public EntryPointFact {
        detail = Map.copyOf(detail);
    }
}
