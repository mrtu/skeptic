package dev.joao.skeptic.core.pr;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * A review thread from the PR snapshot.
 *
 * @param id thread identifier
 * @param path file path, if the thread is attached to a file
 * @param line line number, if the thread is attached to a line
 * @param resolved whether the thread is resolved
 * @param comments thread comments
 */
public record ReviewThread(
        String id, Optional<RepoPath> path, Optional<Integer> line, boolean resolved, List<ThreadComment> comments) {
    public ReviewThread {
        comments = List.copyOf(comments);
    }
}
