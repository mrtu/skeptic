package dev.joao.skeptic.core.overlay;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * Reads the overlay for netspring, joined to the code at a viewed commit (DESIGN §9.6). Staleness is
 * relative to {@code viewed}.
 *
 * <p>Implementation: {@code overlay}. Fake: {@code InMemoryOverlay}. Contract: {@code OverlayQueryContract}.
 */
public interface OverlayQuery {
    /** The netspring commit the overlay was generated from. Empty when no overlay is configured. */
    Optional<CommitSha> overlayCommit();

    /** The overlay module that owns a file. */
    Optional<String> moduleOf(RepoPath path);

    List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed);

    List<OverlayNote> forModule(String module, CommitSha viewed);
}
