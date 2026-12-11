package dev.joao.skeptic.overlay.propose;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.overlay.ProposalKind;
import java.time.Instant;
import java.util.Optional;

/**
 * A learn, flow or flag proposal as stored (DESIGN §12 {@code overlay_proposal}). The payload is untrusted: render it
 * as text.
 *
 * @param id a ULID
 * @param payloadJson the proposal as the agent or the user wrote it, or as last edited
 * @param validation the last validation, run when it was proposed, edited, marked replace or approved
 * @param replace whether the user chose to replace the conflicts the validation lists
 * @param decidedAt when it was approved or rejected
 * @param appliedCommit the {@code repo-overlays} commit that holds it, once applied and committed
 */
public record StoredProposal(
        String id,
        ProposalContext context,
        ProposalKind kind,
        String module,
        String payloadJson,
        Validation validation,
        ProposalStatus status,
        boolean replace,
        Instant createdAt,
        Optional<Instant> decidedAt,
        Optional<CommitSha> appliedCommit) {}
