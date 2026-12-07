package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.internal.read.Blobs;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Files at a review's two sides, read through the read-only git ports for one tool call. HEAD is the
 * scope's head and BASE is the merge-base of the scope's base and head, as GitHub shows a PR.
 */
final class ScopeFiles {
    /** Largest blob an anchor may point into, as for the {@code source} tool. */
    static final int MAX_BLOB_BYTES = Blobs.MAX_BYTES;

    private final GitObjects git;
    private final DiffSource diffs;
    private final ReviewScope scope;
    private final Map<String, FileText> cache = new HashMap<>();
    private Optional<PrDiff> diff = Optional.empty();

    ScopeFiles(GitObjects git, DiffSource diffs, ReviewScope scope) {
        this.git = git;
        this.diffs = diffs;
        this.scope = scope;
    }

    /**
     * The PR diff.
     *
     * @throws DiffUnavailable when the scope's commits are unknown or share no history, or git could not diff them:
     *     a timeout, or a diff over git's output cap (wave 3 review, F3-2)
     */
    PrDiff diff() {
        if (diff.isEmpty()) {
            try {
                diff = Optional.of(diffs.diff(scope.base(), scope.head()));
            } catch (IllegalArgumentException | InfrastructureException e) {
                throw new DiffUnavailable(e);
            }
        }
        return diff.orElseThrow();
    }

    /**
     * The PR diff of the scope's commits cannot be computed. An infrastructure fault the handlers report as
     * {@code unavailable}. Only {@link #diff()} throws it, so a bad argument never reads as "try again later".
     */
    static final class DiffUnavailable extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DiffUnavailable(Throwable cause) {
            super("PR diff unavailable", cause);
        }
    }

    CommitSha commit(Side side) {
        return side == Side.HEAD ? scope.head() : diff().mergeBase();
    }

    FileText file(Side side, RepoPath path) {
        return cache.computeIfAbsent(side + ":" + path.value(), k -> read(side, path));
    }

    private FileText read(Side side, RepoPath path) {
        byte[] bytes;
        switch (Blobs.read(git, commit(side), path, MAX_BLOB_BYTES)) {
            case Blobs.Blob.Missing m -> {
                return new FileText.Missing();
            }
            case Blobs.Blob.TooLarge t -> {
                return new FileText.TooLarge(t.bytes());
            }
            case Blobs.Blob.Content c -> bytes = c.bytes();
        }
        for (byte b : bytes) {
            if (b == 0) {
                return new FileText.Binary();
            }
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.isEmpty()) {
            return new FileText.Text(List.of());
        }
        String[] lines = text.split("\n", -1);
        // A final newline ends the last line rather than starting an empty one
        int count = text.endsWith("\n") ? lines.length - 1 : lines.length;
        return new FileText.Text(List.of(Arrays.copyOf(lines, count)));
    }

    /** What a path holds at one side. */
    sealed interface FileText {
        record Missing() implements FileText {}

        record TooLarge(long bytes) implements FileText {}

        record Binary() implements FileText {}

        record Text(List<String> lines) implements FileText {
            public Text {
                lines = List.copyOf(lines);
            }
        }
    }
}
