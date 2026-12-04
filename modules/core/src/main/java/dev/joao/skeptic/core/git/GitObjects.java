package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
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

    /**
     * Resolves a ref or commit-ish to a full sha. Empty when it does not exist. Rejects
     * {@code -}-prefixed input to prevent option injection.
     *
     * @throws IllegalArgumentException if ref starts with {@code -}
     */
    Optional<CommitSha> resolve(String ref);

    /** The best common ancestor. Empty when the commits share no history. */
    Optional<CommitSha> mergeBase(CommitSha a, CommitSha b);

    /** Every file at a commit matching a glob such as {@code **}{@code /*.java}, sorted by path. */
    List<RepoPath> files(CommitSha commit, String glob);

    /** Whether {@code ancestor} is reachable from {@code descendant}, or equal to it. */
    boolean isAncestor(CommitSha ancestor, CommitSha descendant);

    /**
     * Searches for a pattern at a commit, within files matching the path glob. Returns at most
     * {@code limit} matches, in path-then-line order.
     *
     * @param pattern regex pattern for {@code git grep -E}
     * @param pathGlob path glob to restrict the search, or {@code **} for all files
     * @param limit maximum number of matches to return
     */
    List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit);

    /**
     * Returns the commit log for a path, newest first, at most {@code limit} entries.
     *
     * @param path file path, or the root for the whole commit history
     * @param limit maximum number of log entries to return
     */
    List<LogEntry> log(CommitSha commit, RepoPath path, int limit);

    /**
     * Returns blame information for the given lines in a file. Consecutive lines from the same
     * commit are grouped into one {@link BlameLine}.
     *
     * @param lines line range to blame (1-based, inclusive)
     */
    List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines);
}
