package dev.joao.skeptic.overlay.propose;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.overlay.ProposalSink;
import java.util.List;
import java.util.Optional;

/**
 * Overlay proposals (DESIGN §10, §12): validated against the overlay checkout's head and stored, never written to the
 * overlay. Learn, flow and flag proposals wait for the user. Findings queue for WF-6 to import at the end of their job.
 *
 * <p>As a {@link ProposalSink} it takes the agent's proposals: one that breaks a rule is rejected with the reasons and
 * not stored, so the agent can fix it. One that only conflicts with existing overlay content, or whose symbol checks
 * could not run, is stored for the user, who sees the conflict and may choose to replace it.
 *
 * <p>Implementation: {@code OverlayModule.proposals}. Thread-safe.
 */
public interface Proposals extends ProposalSink {
    /** As {@link #propose}, for a proposal the user made, or one with no review scope. */
    ProposalResult submit(ProposalContext context, OverlayProposal proposal);

    /** Learn, flow and flag proposals in a status, oldest first. */
    List<StoredProposal> list(ProposalStatus status);

    /** The PR's learn, flow and flag proposals, every status, oldest first. */
    List<StoredProposal> forPr(PrNumber pr);

    Optional<StoredProposal> get(String id);

    /**
     * Replaces the payload and validates it again. Allowed while proposed or approved: an approved proposal goes back
     * to proposed, and the replace choice is cleared, since the user has not seen the new conflicts. The kind and the
     * context stay. Stored even when it fails, so the user sees why.
     */
    ProposalChange edit(String id, String payloadJson);

    /**
     * Validates again and approves, only when the validation is {@code ok}: every check ran (an index built since
     * runs the symbol checks now) and every conflict is replaced. Allowed while proposed.
     */
    ProposalChange approve(String id);

    /** Rejects a proposed or approved proposal. Final. */
    ProposalChange reject(String id);

    /**
     * The user chose to replace the existing content the proposal conflicts with, after seeing both: validates again
     * with the conflicts marked replaced. Allowed while proposed, and only when the validation lists a conflict.
     */
    ProposalChange replace(String id);

    /** WF-6: an approved proposal was applied, with the {@code repo-overlays} commit once push and commit ran. */
    ProposalChange markApplied(String id, Optional<CommitSha> commit);

    /**
     * The job's queued overlay findings, oldest first, each validated again now, so WF-6 imports only those still
     * {@code ok} at the overlay checkout's head.
     */
    List<QueuedFinding> queuedFindings(JobId job);

    /** WF-6: a queued finding was imported, with the overlay's id when known. False when it was not queued. */
    boolean markImported(String findingId, Optional<String> overlayId);

    /** WF-6: a queued finding will not be imported. False when it was not queued. */
    boolean markSkipped(String findingId);
}
