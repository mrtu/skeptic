package dev.joao.skeptic.core.facts;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.List;

/**
 * Deterministic facts about a PR at a specific head, computed before the AI review (DESIGN §6.7).
 *
 * @param pr PR number
 * @param head head commit for which facts were computed
 * @param mergeBase merge-base between head and base
 * @param generatedAt when the pack was generated
 * @param facts all facts in this pack
 */
public record FactsPack(PrNumber pr, CommitSha head, CommitSha mergeBase, Instant generatedAt, List<Fact> facts) {
    public FactsPack {
        facts = List.copyOf(facts);
    }
}
