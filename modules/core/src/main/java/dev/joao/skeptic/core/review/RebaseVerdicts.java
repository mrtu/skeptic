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
     * against. Callers compare its {@code from} with the head they care about (the reviewed head) and ignore it when
     * the two differ.
     */
    Optional<RebaseRecord> forHead(PrNumber pr, CommitSha head);
}
