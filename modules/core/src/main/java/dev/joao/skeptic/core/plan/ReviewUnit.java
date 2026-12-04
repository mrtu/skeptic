package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;

/**
 * One changed symbol or group, ordered by risk (DESIGN §6.6).
 *
 * @param bundleJson the context bundle (hunks, callers, callees, tests, overlay notes, standards) as JSON
 */
public record ReviewUnit(
        String id,
        int position,
        double risk,
        String title,
        List<SymbolId> symbols,
        List<RepoPath> paths,
        List<Signal> signals,
        String bundleJson) {
    public ReviewUnit {
        symbols = List.copyOf(symbols);
        paths = List.copyOf(paths);
        signals = List.copyOf(signals);
    }
}
