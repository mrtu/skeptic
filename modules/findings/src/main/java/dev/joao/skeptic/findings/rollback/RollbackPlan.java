package dev.joao.skeptic.findings.rollback;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditPayload;
import java.util.List;

/**
 * What "Revert to here" would do (finding-threads §5.1, OpenAPI {@code RollbackPlan}): the steps that bring the
 * finding's effective state (the store plus its pending edits) back to the one an event left, and where that can only
 * be approximated. Shown before it is applied, and applied only while its {@link #planSha256} still matches.
 *
 * @param to the event the finding is reverted to
 * @param steps undo a pending edit made since the event, or create an inverse edit, in the order they are applied
 * @param approximations where the state cannot be restored exactly, in Skeptic's words
 * @param planSha256 the SHA-256 of the plan, which {@link Rollbacks#apply} compares with the plan made again
 */
public record RollbackPlan(
        FindingKey finding, String to, List<Step> steps, List<String> approximations, String planSha256) {
    public RollbackPlan {
        steps = List.copyOf(steps);
        approximations = List.copyOf(approximations);
    }

    /** Whether the plan does nothing: the finding is already as the event left it. */
    public boolean empty() {
        return steps.isEmpty();
    }

    /** One step of a rollback (OpenAPI {@code RollbackStep}). */
    public sealed interface Step {
        EditKind kind();

        /** A pending edit made since the event, undone rather than inverted. */
        record Undo(EditId edit, EditKind kind) implements Step {}

        /** A new edit, origin {@code ROLLBACK}, that inverts a change made since the event. */
        record Create(EditPayload payload) implements Step {
            @Override
            public EditKind kind() {
                return payload.kind();
            }
        }
    }
}
