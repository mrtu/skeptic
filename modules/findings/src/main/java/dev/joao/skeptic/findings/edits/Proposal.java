package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.model.Severity;
import java.util.List;
import java.util.Optional;

/**
 * The agent's proposal, waiting for the user (finding-threads §3.1, served as {@code Finding.proposals}). Nothing
 * downstream reads it until it is accepted: not the export, the review drafts or a review's plan.
 *
 * @param edit the edit it would become, in the state {@code PROPOSED}, with the job, reply and rationale
 * @param kind what the agent proposed, as its MCP tool names it
 * @param basis the finding as it was when proposed
 * @param changedSince what changed in the finding since then, in the user's words. Not empty means stale: accepting it
 *     needs the user's confirmation ({@link EditOutcome#PROPOSAL_STALE}). Computed when read, never stored
 */
public record Proposal(PendingEdit edit, ProposalKind kind, Basis basis, List<String> changedSince) {
    public Proposal {
        changedSince = List.copyOf(changedSince);
    }

    /** Whether the finding changed since the proposal was made. */
    public boolean stale() {
        return !changedSince.isEmpty();
    }

    /**
     * What a proposal was judged against ({@code pending_edit.basis_json}).
     *
     * @param blockSha256 the hash of the finding's text as the review file last had it, empty for a finding never in it
     * @param pending the finding's pending edits then, oldest first
     * @param primaryAnchor the finding's primary anchor then (side, path, lines and the quoted text's hash),
     *     empty when it had none or for a basis stored before it was kept (T2-5)
     * @param draftTitle a draft's title then: a draft has no block hash, so a resubmission that rewrites it shows here.
     *     Empty for any other finding, and for a basis stored before it was kept
     */
    public record Basis(
            FindingStatus status,
            Severity severity,
            Optional<String> blockSha256,
            List<PendingRef> pending,
            Optional<String> primaryAnchor,
            Optional<String> draftTitle) {
        public Basis {
            pending = List.copyOf(pending);
        }

        /** A basis without the primary anchor and the draft's title, as stored before they were kept. */
        public Basis(FindingStatus status, Severity severity, Optional<String> blockSha256, List<PendingRef> pending) {
            this(status, severity, blockSha256, pending, Optional.empty(), Optional.empty());
        }
    }

    /** One pending edit of a basis. */
    public record PendingRef(EditId id, EditKind kind) {}
}
