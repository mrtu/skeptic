package dev.joao.skeptic.overlay.propose;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.internal.propose.GitHeadFile;
import java.nio.file.Path;
import java.util.Optional;

/**
 * The overlay checkout's head: the commit every CLI write is checked against, and so the commit proposals are
 * validated at (overlay format §1.7). Not the reader's {@code overlayCommit()}, which is the snapshot base.
 */
@FunctionalInterface
public interface CheckoutHead {
    /** The head commit, or empty when it can't be read. */
    Optional<CommitSha> head();

    /**
     * Reads {@code <checkout>/.git/HEAD} as files, never through a process: a detached sha, or a branch through its
     * loose ref or {@code packed-refs}. Nothing outside the checkout is read.
     */
    static CheckoutHead of(Path checkout) {
        return new GitHeadFile(checkout);
    }
}
