package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;

/**
 * Read-only access to objects in Skeptic's main clone. Never touches a working tree.
 *
 * <p>Implementation: {@code git}. Fake: {@code InMemoryGit}. Contract: {@code GitContract}.
 */
public interface GitObjects {
    /** File content at a commit. Empty when the path does not exist there. */
    Optional<byte[]> blob(CommitSha commit, RepoPath path);

    /** Resolves a ref or commit-ish to a full sha. Empty when it does not exist. */
    Optional<CommitSha> resolve(String ref);

    /** The best common ancestor. Empty when the commits share no history. */
    Optional<CommitSha> mergeBase(CommitSha a, CommitSha b);

    /** Every file at a commit matching a glob such as {@code **}{@code /*.java}, sorted by path. */
    List<RepoPath> files(CommitSha commit, String glob);

    /** Whether {@code ancestor} is reachable from {@code descendant}, or equal to it. */
    boolean isAncestor(CommitSha ancestor, CommitSha descendant);
}
