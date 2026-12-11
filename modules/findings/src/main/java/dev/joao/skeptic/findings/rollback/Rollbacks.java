package dev.joao.skeptic.findings.rollback;

import dev.joao.skeptic.core.model.FindingKey;
import java.util.Optional;

/**
 * "Revert to here" for one finding (finding-threads §5.1). Nothing is rewritten: a rollback adds pending edits that
 * invert what changed since an event, which the user exports like any edit, and the events in between stay. A rollback
 * can itself be rolled back.
 *
 * <p>The plan compares the event's {@code after} (the store's state then, and the edits pending then) with the
 * finding's effective state now (the store plus its pending edits):
 *
 * <ul>
 *   <li>A pending edit made since the event is undone rather than inverted.
 *   <li>Severity: a {@code SEVERITY} edit to the old one. Title, {@code What}, {@code Failure}, {@code Rule}: a
 *       {@code TEXT} edit with the old values. {@code Where} or the primary anchor: an {@code ANCHOR} edit with the old
 *       anchor at its own commit, which the next merge carries to the head.
 *   <li>Open then, closed now: a {@code REOPEN}, which needs the finding's stored text, and a linter that takes a
 *       reopened id (else an approximation says to add it again). Closed then, open now: a {@code VOID} naming the
 *       event, approximate for a Fixed or Not relevant finding, which a human pass can only void.
 * </ul>
 *
 * Thread messages and proposals are history, not state, and are never reverted.
 *
 * <p>Implementation: {@code FindingsModule.rollbacks}.
 */
public interface Rollbacks {
    /** The code of a rollback refused because the plan changed since it was shown. */
    String ROLLBACK_PLAN_CHANGED = "ROLLBACK_PLAN_CHANGED";

    /**
     * The plan that reverts the finding to the state {@code toEvent} left. Empty when the finding has no such event, or
     * the event left no finding.
     */
    Optional<RollbackPlan> plan(FindingKey finding, String toEvent);

    /**
     * Applies the plan, if it is still the one with {@code planSha256}: undoes the pending edits made since and creates
     * the inverse edits as the user's, origin {@code ROLLBACK} and {@code PENDING}, in one transaction with one {@code
     * ROLLBACK_REQUESTED} event that names the target event. A plan that moved since is refused with {@link
     * #ROLLBACK_PLAN_CHANGED}.
     */
    RollbackOutcome apply(FindingKey finding, String toEvent, String planSha256, String by);
}
