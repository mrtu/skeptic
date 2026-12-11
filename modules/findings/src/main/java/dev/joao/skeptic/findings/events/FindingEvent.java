package dev.joao.skeptic.findings.events;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.Optional;

/**
 * One change to a finding (OpenAPI {@code FindingEvent}), append-only: never updated, deleted or pruned.
 *
 * @param id a ULID, the order of the events
 * @param seq 1, 2, 3... per finding
 * @param reason why, in the operation's words or the user's (a void reason). Untrusted
 * @param head the PR head the change was made at, when the operation knows it
 * @param before the finding before the change. Empty for a creation and for a backfilled event
 * @param after the finding after the change. Empty once it is gone: a discarded draft, an undone add
 * @param backfilled folded from records kept before history was, so {@code before} is unknown
 */
public record FindingEvent(
        String id,
        FindingKey finding,
        PrNumber pr,
        int seq,
        Instant at,
        Actor actor,
        EventOperation operation,
        Optional<String> reason,
        Optional<CommitSha> head,
        Optional<FindingSnapshot> before,
        Optional<FindingSnapshot> after,
        EventRefs refs,
        boolean backfilled) {

    /** The event changed the finding's state, so "Revert to here" can be offered (OpenAPI {@code revertible}). */
    public boolean revertible() {
        return after.isPresent() && !after.equals(before);
    }
}
