package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.Optional;

/**
 * An edit waiting for an export (OpenAPI {@code PendingEdit}), or a proposal waiting for the user.
 *
 * @param finding the finding it edits. For an {@link EditPayload.Add} the finding it created
 * @param by who made it, as the app names the user: the user who accepted a proposal, {@link PendingEdits#AGENT} for
 *     a proposal not yet accepted
 * @param createdAt when it was made
 * @param origin the user's, the agent's proposal or a rollback's
 * @param proposal for an edit that started as the agent's proposal: the job, its reply and its rationale
 */
public record PendingEdit(
        EditId id,
        PrNumber pr,
        FindingKey finding,
        EditPayload payload,
        String by,
        Instant createdAt,
        EditOrigin origin,
        Optional<Proposed> proposal) {

    /** The user's edit. */
    public PendingEdit(EditId id, PrNumber pr, FindingKey finding, EditPayload payload, String by, Instant createdAt) {
        this(id, pr, finding, payload, by, createdAt, EditOrigin.USER, Optional.empty());
    }

    public PendingEdit {
        if ((origin == EditOrigin.AGENT_PROPOSAL) != proposal.isPresent()) {
            throw new IllegalArgumentException("an edit has a proposal exactly when the agent proposed it");
        }
    }

    public EditKind kind() {
        return payload.kind();
    }

    /**
     * Where an edit the agent proposed came from. Text is the agent's, untrusted.
     *
     * @param job the {@code ASK} job that proposed it
     * @param message the agent's reply that justified it, once the job is sealed
     * @param rationale why the agent proposed it
     */
    public record Proposed(JobId job, Optional<String> message, String rationale) {}
}
