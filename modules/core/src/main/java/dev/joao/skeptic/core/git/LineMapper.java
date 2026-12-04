package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;

/**
 * Maps lines of a file from one commit to another, following renames. Used to carry anchors to a new head
 * (DESIGN §7.7).
 *
 * <p>Implementation: {@code git}. Fake: {@code InMemoryGit}. Contract: {@code GitContract}.
 */
public interface LineMapper {
    /**
     * Where {@code lines} of {@code path} at {@code from} are at {@code to}. Unchanged lines map exactly.
     * Empty when any line in the range was changed or removed, or the file no longer exists.
     */
    Optional<MappedRange> map(RepoPath path, LineRange lines, CommitSha from, CommitSha to);

    /** A mapped range and the file's path at the target commit, which differs after a rename. */
    record MappedRange(RepoPath path, LineRange lines) {}
}
