package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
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
    static final int MAX_BLOB_BYTES = 2 * 1024 * 1024;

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
     * @throws IllegalArgumentException when the scope's commits are unknown or share no history
     */
    PrDiff diff() {
        if (diff.isEmpty()) {
            diff = Optional.of(diffs.diff(scope.base(), scope.head()));
        }
        return diff.orElseThrow();
    }

    CommitSha commit(Side side) {
        return side == Side.HEAD ? scope.head() : diff().mergeBase();
    }

    FileText file(Side side, RepoPath path) {
        return cache.computeIfAbsent(side + ":" + path.value(), k -> read(side, path));
    }

    private FileText read(Side side, RepoPath path) {
        Optional<byte[]> blob = git.blob(commit(side), path);
        if (blob.isEmpty()) {
            return new FileText.Missing();
        }
        byte[] bytes = blob.get();
        if (bytes.length > MAX_BLOB_BYTES) {
            return new FileText.TooLarge(bytes.length);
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

        record TooLarge(int bytes) implements FileText {}

        record Binary() implements FileText {}

        record Text(List<String> lines) implements FileText {
            public Text {
                lines = List.copyOf(lines);
            }
        }
    }
}
