package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;

/**
 * A {@code file:line} or {@code file:start-end} the overlay cites, in the numbering of the commit it was written at.
 * Lines are 1-based.
 *
 * @param file the repository path, resolved from the module-relative or {@code /}-prefixed form the overlay writes
 * @param endLine the last line, {@code line} itself for a single line
 */
public record OverlayEvidence(RepoPath file, int line, int endLine) {
    public OverlayEvidence {
        if (line < 1) {
            throw new IllegalArgumentException("line must be at least 1: " + line);
        }
        if (endLine < line) {
            throw new IllegalArgumentException("end line before line: " + line + "-" + endLine);
        }
    }

    /** A single line. */
    public OverlayEvidence(RepoPath file, int line) {
        this(file, line, line);
    }

    public LineRange lines() {
        return LineRange.of(line, endLine);
    }

    @Override
    public String toString() {
        return file + ":" + lines();
    }
}
