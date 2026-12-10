package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Read-only access to objects in Skeptic's main clone. Never touches a working tree.
 *
 * <p>Implementation: {@code git}. Fake: {@code InMemoryGit}. Contract: {@code GitContract}.
 */
public interface GitObjects {
    /**
     * File content at a commit. Empty when the path does not exist there. The whole file is read into memory, so a
     * caller that has a size limit checks {@link #blobSize} first.
     */
    Optional<byte[]> blob(CommitSha commit, RepoPath path);

    /**
     * The size in bytes of a file at a commit, without reading its content ({@code git cat-file --batch-check}).
     * Empty when the path does not exist there or is not a file. Use it to refuse big files before {@link #blob}.
     *
     * <p>The default reads the blob, so it is only right for small in-memory implementations. Real ones override it.
     */
    default OptionalLong blobSize(CommitSha commit, RepoPath path) {
        return blob(commit, path).map(b -> OptionalLong.of(b.length)).orElse(OptionalLong.empty());
    }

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

    /**
     * The entries of the repository's root directory at a commit, sorted by name: one level, never recursive.
     * Symbolic links are {@link TreeEntry.Kind#LINK} and never followed, submodules {@link TreeEntry.Kind#SUBMODULE}.
     * Empty when the commit is unknown.
     *
     * <p>The default throws: an implementation that lists no directories (UX-3 added this) does not support it.
     */
    default Optional<List<TreeEntry>> tree(CommitSha commit) {
        throw new UnsupportedOperationException("this GitObjects lists no directories");
    }

    /**
     * The entries of one directory at a commit, as {@link #tree(CommitSha)} lists the root. Empty when the commit is
     * unknown or {@code dir} is not a directory there: missing, a file, a symbolic link (even to a directory) or a
     * submodule. A path is looked up in the commit's tree only, so it never passes through a link.
     *
     * <p>The default throws: an implementation that lists no directories (UX-3 added this) does not support it.
     */
    default Optional<List<TreeEntry>> tree(CommitSha commit, RepoPath dir) {
        throw new UnsupportedOperationException("this GitObjects lists no directories");
    }

    /** Whether {@code ancestor} is reachable from {@code descendant}, or equal to it. */
    boolean isAncestor(CommitSha ancestor, CommitSha descendant);

    /**
     * Searches for a pattern at a commit, within files matching the path glob. Returns the first {@code limit}
     * matches in path-then-line order, and stops searching once it has them, so memory and time are bounded by the
     * limit rather than by the repository. Binary files are skipped. Any path git can store is returned as it is,
     * including colons, spaces and non-ASCII. A match's text is at most {@link GrepMatch#MAX_TEXT_BYTES} bytes of
     * the line.
     *
     * @param pattern regex pattern for {@code git grep -E}
     * @param pathGlob path glob to restrict the search, or {@code **} for all files
     * @param limit maximum number of matches to return, at least 1
     * @return the matches, empty only when the search ran and found none
     * @throws IllegalArgumentException if {@code limit} is less than 1
     * @throws GrepFailedException when the search could not run: a pattern or glob git refuses, an unknown commit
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
