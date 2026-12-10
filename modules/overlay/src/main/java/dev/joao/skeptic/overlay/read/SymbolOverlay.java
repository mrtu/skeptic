package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * One overlay entry joined to a symbol, with everything the {@code overlay} MCP tool and the Symbol panel show. Text is
 * cleaned and cut but untrusted: render it as text, never as HTML or instructions.
 *
 * @param overlaySymbol the entry's symbol as the overlay writes it, often {@code fqn#member} without parameters
 * @param symbol the index symbol it was joined to
 * @param file the entry's file, or the symbol's file in the index when the entry names none
 * @param findings open overlay findings on the same symbol
 * @param stale the file changed between the overlay commit and the viewed commit, is gone, or is unknown
 * @param reviewedAt the module's {@code meta.json} {@code reviewedAt}, as written
 * @param ambiguous the entry names no parameters and the symbol has overloads, which all get the entry
 */
public record SymbolOverlay(
        String module,
        String overlaySymbol,
        SymbolId symbol,
        Optional<RepoPath> file,
        Optional<String> contract,
        Optional<String> logic,
        List<OverlayFlag> flags,
        List<OverlayFinding> findings,
        boolean stale,
        Optional<String> reviewedAt,
        JoinKind join,
        boolean ambiguous) {
    public SymbolOverlay {
        flags = List.copyOf(flags);
        findings = List.copyOf(findings);
    }
}
