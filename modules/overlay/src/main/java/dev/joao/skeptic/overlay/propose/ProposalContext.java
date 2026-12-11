package dev.joao.skeptic.overlay.propose;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Optional;

/**
 * Where a proposal comes from: the PR whose base and head its cited lines are numbered in, and the job, absent for one
 * the user made in the UI ("Record this path").
 */
public record ProposalContext(Optional<JobId> job, PrNumber pr, CommitSha base, CommitSha head) {
    /** The context of an agent's proposal, from its job's scope. */
    public static ProposalContext of(ReviewScope scope) {
        return new ProposalContext(Optional.of(scope.job()), scope.pr(), scope.base(), scope.head());
    }
}
