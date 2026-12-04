package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Set;

/**
 * What a review job may submit against: its PR, pinned commits and the finding ids in {@code previous.md}.
 * The MCP layer derives it from the job's bearer token.
 */
public record ReviewScope(JobId job, PrNumber pr, CommitSha base, CommitSha head, Set<FindingFileId> previousIds) {
    public ReviewScope {
        previousIds = Set.copyOf(previousIds);
    }
}
