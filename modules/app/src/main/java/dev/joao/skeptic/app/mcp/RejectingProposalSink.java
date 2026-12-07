package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.overlay.ProposalSink;
import java.util.List;

/**
 * The {@link ProposalSink} until the overlay module provides one (M4): every proposal is rejected. The overlay tools
 * are not registered meanwhile, so this only satisfies {@code SubmitTools.register}.
 */
public final class RejectingProposalSink implements ProposalSink {

    static final String REASON = "overlay proposals arrive in M4";

    @Override
    public ProposalResult propose(ReviewScope scope, OverlayProposal proposal) {
        return new ProposalResult.Rejected(List.of(REASON));
    }
}
