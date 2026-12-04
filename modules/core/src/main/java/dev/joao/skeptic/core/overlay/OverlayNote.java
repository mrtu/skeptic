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
 */
public record OverlayNote(
        String module, String kind, Optional<SymbolId> symbol, Optional<RepoPath> path, String text, boolean stale) {}
