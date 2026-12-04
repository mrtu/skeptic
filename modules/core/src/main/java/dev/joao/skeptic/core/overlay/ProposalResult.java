package dev.joao.skeptic.core.overlay;

import java.util.List;

/** The answer to a proposal: queued with an id, or rejected with reasons the agent can act on. */
public sealed interface ProposalResult {
    record Queued(String id) implements ProposalResult {}

    record Rejected(List<String> reasons) implements ProposalResult {
        public Rejected {
            reasons = List.copyOf(reasons);
        }
    }
}
