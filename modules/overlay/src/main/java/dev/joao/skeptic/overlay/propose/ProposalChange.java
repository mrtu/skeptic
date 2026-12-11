package dev.joao.skeptic.overlay.propose;

/** The answer to a change the user asked for: done, no such proposal, or refused with the reason. */
public sealed interface ProposalChange {
    /** The proposal after the change. */
    record Changed(StoredProposal proposal) implements ProposalChange {}

    record NotFound(String id) implements ProposalChange {}

    /**
     * The change is not allowed now: a final status, a validation that is not {@code ok}, nothing to replace, or a
     * concurrent change. {@code proposal} is the proposal as it stands, with the validation that was just run.
     */
    record Refused(StoredProposal proposal, String reason) implements ProposalChange {}
}
