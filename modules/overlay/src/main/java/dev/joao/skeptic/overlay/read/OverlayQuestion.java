package dev.joao.skeptic.overlay.read;

import java.util.List;

/**
 * A question the overlay maps to the files that answer it (overlay format §1.5), the main retrieval signal. Not an
 * IDX-2 entry point, so the UI calls it a question. Untrusted text.
 *
 * @param files repository paths of files or directories, a directory ending in {@code /}
 * @param source where it was read: {@code meta.json} or {@code global-index.yaml}
 */
public record OverlayQuestion(String question, List<String> files, String source) {
    public OverlayQuestion {
        files = List.copyOf(files);
    }
}
