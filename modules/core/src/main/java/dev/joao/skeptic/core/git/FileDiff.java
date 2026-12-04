package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * The change to one file.
 *
 * @param basePath absent for an added file
 * @param headPath absent for a deleted file
 * @param baseMode file mode at base (octal: 100644, 100755, 120000, 160000), absent for an added file
 * @param headMode file mode at head (octal: 100644, 100755, 120000, 160000), absent for a deleted file
 * @param similarity rename or copy similarity in percent, 100 for an exact rename, 0 otherwise
 * @param binary true for binary content, which has no hunks
 * @param hunks with three lines of context, as GitHub shows them
 */
public record FileDiff(
        ChangeType change,
        Optional<RepoPath> basePath,
        Optional<RepoPath> headPath,
        Optional<String> baseMode,
        Optional<String> headMode,
        int similarity,
        boolean binary,
        List<Hunk> hunks) {
    public FileDiff {
        hunks = List.copyOf(hunks);
        baseMode.ifPresent(FileDiff::validateMode);
        headMode.ifPresent(FileDiff::validateMode);
    }

    private static void validateMode(String mode) {
        if (!mode.matches("1[0246]0[0-7]{3}")) {
            throw new IllegalArgumentException("invalid file mode: " + mode);
        }
    }

    /** The head path, or the base path for a deletion. */
    public RepoPath path() {
        return headPath.or(() -> basePath).orElseThrow();
    }

    public int additions() {
        return count(DiffLine.Kind.ADDED);
    }

    public int deletions() {
        return count(DiffLine.Kind.REMOVED);
    }

    private int count(DiffLine.Kind kind) {
        return (int) hunks.stream()
                .flatMap(h -> h.lines().stream())
                .filter(l -> l.kind() == kind)
                .count();
    }
}
