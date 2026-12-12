package dev.joao.skeptic.core.pr;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import java.util.List;
import java.util.Optional;

/**
 * A review thread from the PR snapshot.
 *
 * <p>GitHub keeps two positions for a line thread: {@code line} on {@code commit}, carried forward while the code
 * around it stays, and {@code originalLine} on {@code originalCommit}, where it was written. An outdated thread has
 * lost its current position, so its {@code line} is the original one and only {@code originalCommit} tells where it
 * means. Snapshots synced before the skill printed these (2026-12-11) have none of them.
 *
 * @param id thread identifier
 * @param path file path, if the thread is attached to a file
 * @param line line number, if the thread is attached to a line
 * @param resolved whether the thread is resolved
 * @param comments thread comments
 * @param side the diff column of the line, GitHub's {@code RIGHT} as HEAD and {@code LEFT} as BASE, if known
 * @param commit the commit {@code line} refers to, if GitHub gave one
 * @param originalCommit the commit the thread was written on, if GitHub gave one
 * @param originalLine the line the thread was written on, in {@code originalCommit}, if GitHub gave one
 * @param outdated GitHub marks the thread outdated: the code it was on has changed since
 */
public record ReviewThread(
        String id,
        Optional<RepoPath> path,
        Optional<Integer> line,
        boolean resolved,
        List<ThreadComment> comments,
        Optional<Side> side,
        Optional<CommitSha> commit,
        Optional<CommitSha> originalCommit,
        Optional<Integer> originalLine,
        boolean outdated) {
    public ReviewThread {
        comments = List.copyOf(comments);
    }

    /** A thread without GitHub's side, commits or original line, as snapshots before 2026-12-11 have it. */
    public ReviewThread(
            String id,
            Optional<RepoPath> path,
            Optional<Integer> line,
            boolean resolved,
            List<ThreadComment> comments) {
        this(
                id,
                path,
                line,
                resolved,
                comments,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                false);
    }
}
