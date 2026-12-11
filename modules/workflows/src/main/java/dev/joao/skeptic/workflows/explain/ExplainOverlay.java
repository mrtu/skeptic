package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.overlay.read.ModuleOverlay;
import dev.joao.skeptic.overlay.read.OverlayReader;
import java.util.List;
import java.util.Optional;

/**
 * What an explanation reads of the overlay (AI-9, explain-mode §7.1): the notes on each story's symbols for its
 * context, and the overlay commit of each module the stories touch, recorded with the explanation so a change of it
 * marks the explanation out of date. Everything read is untrusted text.
 */
public interface ExplainOverlay {
    /** The overlay module that owns a file, empty without an overlay or a module for it. */
    Optional<String> moduleOf(RepoPath path);

    /**
     * The module's overlay commit as the overlay last read it ({@code meta.json} {@code sourceHash}), empty when it
     * has none.
     */
    Optional<String> commitOf(String module, CommitSha viewed);

    /** The overlay's notes on a symbol at the viewed commit. */
    List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed);

    /** No overlay: no module, no commit, no note. */
    static ExplainOverlay none() {
        return new ExplainOverlay() {
            @Override
            public Optional<String> moduleOf(RepoPath path) {
                return Optional.empty();
            }

            @Override
            public Optional<String> commitOf(String module, CommitSha viewed) {
                return Optional.empty();
            }

            @Override
            public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                return List.of();
            }
        };
    }

    /**
     * The overlay through a query port. A module's commit is the one its own {@code meta.json} names when the query is
     * OVL-3's {@link OverlayReader}, else the overlay's one commit.
     */
    static ExplainOverlay of(OverlayQuery query) {
        return new ExplainOverlay() {
            @Override
            public Optional<String> moduleOf(RepoPath path) {
                return query.moduleOf(path);
            }

            @Override
            public Optional<String> commitOf(String module, CommitSha viewed) {
                if (query instanceof OverlayReader reader) {
                    return reader.module(module, viewed).flatMap(ModuleOverlay::sourceHash);
                }
                return query.overlayCommit().map(CommitSha::hex);
            }

            @Override
            public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                return query.forSymbol(symbol, viewed);
            }
        };
    }
}
