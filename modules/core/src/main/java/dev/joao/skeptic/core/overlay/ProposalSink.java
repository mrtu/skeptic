package dev.joao.skeptic.core.overlay;

/**
 * Validates and stores overlay proposals. Nothing is written to the overlay here (DESIGN §10).
 *
 * <p>Implementation: {@code overlay}. Fake: {@code InMemoryProposals}. Contract: {@code ProposalSinkContract}.
 */
public interface ProposalSink {
    ProposalResult propose(OverlayProposal proposal);
}
