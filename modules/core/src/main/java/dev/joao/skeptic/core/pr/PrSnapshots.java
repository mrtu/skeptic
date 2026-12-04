package dev.joao.skeptic.core.pr;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
import java.util.Optional;

/**
 * Stores PR snapshots, one per (PR, head). Saving the same head again replaces it.
 *
 * <p>Implementation: {@code workflows}. Fake: {@code InMemoryPrSnapshots}. Contract: {@code PrSnapshotsContract}.
 */
public interface PrSnapshots {
    void save(PrSnapshot snapshot);

    /** The most recently synced snapshot of a PR. */
    Optional<PrSnapshot> latest(PrNumber pr);

    Optional<PrSnapshot> at(PrNumber pr, CommitSha head);

    /** Every head synced for a PR, newest first. */
    List<PrSnapshot> history(PrNumber pr);

    /** All synced PRs, ordered by PR number. */
    List<PrNumber> list();
}
