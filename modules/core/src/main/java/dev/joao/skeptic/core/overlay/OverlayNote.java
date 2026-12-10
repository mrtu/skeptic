package dev.joao.skeptic.core.overlay;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Optional;

/**
 * One overlay entry joined to the code: a contract, logic note, flag, surface or open overlay finding.
 *
 * @param kind the overlay's own kind, e.g. {@code contract}, {@code logic}, {@code flag}, {@code finding}, {@code gql-field}
 * @param text trimmed for display and prompts. Untrusted: rendered as text, never as HTML
 * @param stale true when the file changed between the overlay's source hash and the viewed commit
 * @param byName true when the entry was joined to the symbol by type and member name only, not through the index (no
 *     index at the viewed commit, a symbol the index does not hold, or code that may have moved): a guess that may be
 *     about another declaration of that name, so a client shows it as one (wave UXa review, OVL1-11). False for module
 *     notes and for joins the index confirmed
 */
public record OverlayNote(
        String module,
        String kind,
        Optional<SymbolId> symbol,
        Optional<RepoPath> path,
        String text,
        boolean stale,
        boolean byName) {

    /** A note the index joined, or one not joined to a symbol: not a guess. */
    public OverlayNote(
            String module,
            String kind,
            Optional<SymbolId> symbol,
            Optional<RepoPath> path,
            String text,
            boolean stale) {
        this(module, kind, symbol, path, text, stale, false);
    }
}
