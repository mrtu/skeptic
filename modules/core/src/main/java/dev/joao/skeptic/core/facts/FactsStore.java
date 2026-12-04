package dev.joao.skeptic.core.facts;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Optional;

/**
 * Stores and retrieves facts packs per (PR, head). Saving the same head again replaces it.
 *
 * <p>Implementation: {@code analyse}. Fake: {@code InMemoryFactsStore}. Contract: {@code
 * FactsStoreContract}.
 */
public interface FactsStore {
    /** Saves a facts pack, replacing any existing pack for the same PR and head. */
    void save(FactsPack pack);

    /** The latest facts pack for a PR. */
    Optional<FactsPack> latest(PrNumber pr);

    /** The facts pack for a specific PR and head. */
    Optional<FactsPack> at(PrNumber pr, CommitSha head);
}
