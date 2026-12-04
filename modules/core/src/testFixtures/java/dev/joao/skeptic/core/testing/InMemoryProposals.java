package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.overlay.ProposalSink;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A {@link ProposalSink} that queues everything for a known module and rejects the rest. The real
 * validation rules belong to {@code overlay}.
 */
public final class InMemoryProposals implements ProposalSink {
    private final Set<String> modules;
    private final List<OverlayProposal> queued = new ArrayList<>();

    public InMemoryProposals(Set<String> modules) {
        this.modules = Set.copyOf(modules);
    }

    @Override
    public synchronized ProposalResult propose(
            dev.joao.skeptic.core.finding.ReviewScope scope, OverlayProposal proposal) {
        if (!modules.contains(proposal.module())) {
            return new ProposalResult.Rejected(List.of("unknown overlay module: " + proposal.module()));
        }
        queued.add(proposal);
        return new ProposalResult.Queued("proposal-" + queued.size());
    }

    public synchronized List<OverlayProposal> queued() {
        return List.copyOf(queued);
    }
}
