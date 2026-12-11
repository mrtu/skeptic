package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.CommitSha;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * What the reader loaded and what went wrong.
 *
 * @param loadedAt when the state in use was loaded, absent before the first successful load
 * @param modules modules loaded
 * @param commit the overlay commit, as {@link OverlayReader#overlayCommit()}
 * @param sourceHashIssues modules whose {@code status.sourceHash} is missing or does not resolve, so their notes are
 *     stale. Modules at different commits are normal: each is judged against its own
 * @param errors files skipped or cut, and a failed reload. A failed reload keeps the last good state
 */
public record OverlayStatus(
        Optional<Instant> loadedAt,
        int modules,
        Optional<CommitSha> commit,
        List<String> sourceHashIssues,
        List<LoadError> errors) {
    public OverlayStatus {
        sourceHashIssues = List.copyOf(sourceHashIssues);
        errors = List.copyOf(errors);
    }

    /**
     * A problem with one file.
     *
     * @param file the path relative to the overlay checkout
     */
    public record LoadError(String file, String message) {}
}
