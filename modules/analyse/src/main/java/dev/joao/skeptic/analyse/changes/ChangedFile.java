package dev.joao.skeptic.analyse.changes;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * One file of the PR's diff, with its layer and the standards that apply to it.
 *
 * @param path the head path, or the base path for a deletion
 * @param basePath the path at the merge-base, absent for an added file
 * @param status how the file changed
 * @param layer the layer of the first layer rule matching {@code path}
 * @param javaSymbols true when the index declares symbols in the file at either side. When either side's index is
 *     not ready, a {@code .java} path counts as holding symbols, since nothing says otherwise
 * @param symbolsKnown false when a side's index is not ready, or when it skipped files and lists no symbols for this
 *     Java file at a side where the file exists, so it may be one it skipped. The file's symbols are then not listed
 * @param claudeMd the project {@code CLAUDE.md} files that apply: the root one and the one in every directory above
 *     the file, as they exist at the merge-base, root first
 * @param skillReferences the {@code /code-review} skill references the layer rules name for the path, such as
 *     {@code backend-polymon.md}, in rule order
 */
public record ChangedFile(
        RepoPath path,
        Optional<RepoPath> basePath,
        ChangeType status,
        Layer layer,
        boolean javaSymbols,
        boolean symbolsKnown,
        List<RepoPath> claudeMd,
        List<String> skillReferences) {
    public ChangedFile {
        claudeMd = List.copyOf(claudeMd);
        skillReferences = List.copyOf(skillReferences);
    }
}
