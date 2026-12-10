package dev.joao.skeptic.core.review;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Optional;

/**
 * Stores the rebase verdicts sync records, one per (PR, from head, to head) (UX §3.1). The API reads them for a PR's
 * freshness and the carry-forward job checks them, neither depending on the workflows code.
 *
 * <p>Implementation: {@code workflows} (UX-1). Fake: {@code InMemoryRebaseVerdicts}. Contract: {@code
 * RebaseVerdictsContract}.
 */
public interface RebaseVerdicts {
    /** Stores a verdict. Recording the same (PR, from, to) again replaces it, so a resumed sync leaves one verdict. */
    void record(RebaseRecord record);

    /**
     * The most recently recorded verdict whose {@code to} is the given head of the PR, whichever head it was checked
     * against. A caller that cares about one previous head asks {@link #forPair} instead: a newer verdict against
     * another head would hide the one it wants here (wave UXa review, UXC-1).
     */
    Optional<RebaseRecord> forHead(PrNumber pr, CommitSha head);

    /**
     * The verdict recorded for {@code to} checked against {@code from}, whatever was recorded for {@code to} against
     * other heads since (UXC-1).
     *
     * <p>The default reads {@link #forHead} and keeps it only when its {@code from} matches, which fails safe (no
     * verdict) when a newer verdict for another head exists. Every store overrides it with a lookup by pair.
     */
    default Optional<RebaseRecord> forPair(PrNumber pr, CommitSha from, CommitSha to) {
        return forHead(pr, to).filter(r -> r.from().equals(from));
    }
}
