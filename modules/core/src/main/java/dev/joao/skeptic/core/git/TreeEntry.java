package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.RepoPath;

/**
 * One entry of a directory at a commit ({@code git ls-tree}). The name comes from the PR's tree, so it is untrusted.
 *
 * @param name the entry's own name, the last segment of {@code path}
 * @param path the entry's path from the repository root
 * @param kind what git stores there
 */
public record TreeEntry(String name, RepoPath path, Kind kind) {
    public TreeEntry {
        Checks.require(name.equals(path.fileName()), "name is not the last segment of " + path);
    }

    /** What a tree entry is, by its git mode. */
    public enum Kind {
        /** A directory (mode {@code 040000}). */
        DIR,
        /** A file, executable or not (modes {@code 100644}, {@code 100755}). */
        FILE,
        /** A symbolic link (mode {@code 120000}). Its target is never followed. */
        LINK,
        /** A submodule (mode {@code 160000}), a commit of another repository. */
        SUBMODULE
    }
}
