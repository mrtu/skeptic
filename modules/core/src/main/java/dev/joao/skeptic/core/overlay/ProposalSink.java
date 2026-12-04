package dev.joao.skeptic.core.overlay;

import dev.joao.skeptic.core.finding.ReviewScope;

/**
 * Validates and stores overlay proposals. Nothing is written to the overlay here (DESIGN §10).
 *
 * <p>Implementation: {@code overlay}. Fake: {@code InMemoryProposals}.
 */
public interface ProposalSink {
    /**
     * Validates and stores an overlay proposal within the given review scope. The scope provides
     * base and head commits for validation of anchors and evidence (DESIGN §10).
     */
    ProposalResult propose(ReviewScope scope, OverlayProposal proposal);
}
