package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;

/**
 * An edit waiting for an export (OpenAPI {@code PendingEdit}).
 *
 * @param finding the finding it edits. For an {@link EditPayload.Add} the finding it created
 * @param by who made it, as the app names the user
 * @param createdAt when it was made
 */
public record PendingEdit(
        EditId id, PrNumber pr, FindingKey finding, EditPayload payload, String by, Instant createdAt) {

    public EditKind kind() {
        return payload.kind();
    }
}
