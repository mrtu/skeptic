package dev.joao.skeptic.core.facts;

import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.CommitSha;

/**
 * A measured, deterministic fact about a PR. Each fact carries its source and the commit it was
 * measured at (DESIGN §6.7).
 *
 * @param id fact identifier within the pack, e.g. {@code F1}, {@code F2}
 * @param kind category of the fact
 * @param source where the fact was measured
 * @param commit commit at which the fact was measured
 * @param title human-readable summary
 * @param payloadJson JSON payload with the fact's details
 */
public record Fact(String id, FactKind kind, FactSource source, CommitSha commit, String title, String payloadJson) {
    public Fact {
        Checks.require(id != null && id.matches("F\\d+"), "id must be F<number>");
        Checks.require(!title.isBlank(), "title must not be blank");
    }
}
