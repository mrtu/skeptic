package dev.joao.skeptic.findings.rollback;

import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdit;
import java.util.List;
import java.util.Optional;

/** The result of {@link Rollbacks#apply}: the edits made and undone, or refused. A refusal changes nothing. */
public sealed interface RollbackOutcome {

    /**
     * The rollback is recorded as pending edits (OpenAPI {@code RollbackApplied}).
     *
     * @param event the {@code ROLLBACK_REQUESTED} event, empty when the plan had nothing to do
     * @param created the edits created, origin {@code ROLLBACK} and {@code PENDING}
     * @param undone the pending edits made since the event, undone
     */
    record Applied(Optional<String> event, List<PendingEdit> created, List<EditId> undone) implements RollbackOutcome {
        public Applied {
            created = List.copyOf(created);
            undone = List.copyOf(undone);
        }
    }

    /**
     * Refused: no such finding or event (404), a blank name (400), or the plan changed since it was shown (409 with
     * code {@link Rollbacks#ROLLBACK_PLAN_CHANGED}).
     */
    record Refused(EditOutcome.Refusal refusal, List<String> reasons, Optional<String> code)
            implements RollbackOutcome {
        public Refused {
            reasons = List.copyOf(reasons);
            if (reasons.isEmpty()) {
                throw new IllegalArgumentException("a refusal needs a reason");
            }
        }
    }
}
