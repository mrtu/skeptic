package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * A PR diff with GitHub's three-dot semantics: from the merge-base of base and head to head, with rename
 * detection. Files are sorted by {@link FileDiff#path()}.
 */
public record PrDiff(CommitSha mergeBase, CommitSha head, List<FileDiff> files) {
    public PrDiff {
        files = List.copyOf(files);
    }

    public Optional<FileDiff> file(RepoPath path) {
        return files.stream()
                .filter(f ->
                        f.headPath().equals(Optional.of(path)) || f.basePath().equals(Optional.of(path)))
                .findFirst();
    }
}
