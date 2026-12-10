package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.RepoPath;

/** A {@code file:line} the overlay cites, in overlay-commit numbering. Line is 1-based. */
public record OverlayEvidence(RepoPath file, int line) {
    public OverlayEvidence {
        if (line < 1) {
            throw new IllegalArgumentException("line must be at least 1: " + line);
        }
    }

    @Override
    public String toString() {
        return file + ":" + line;
    }
}
