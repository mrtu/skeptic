package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.Set;

/**
 * What an {@code ASK} job on a finding may read and propose against (THR §2.3): one PR, the commits the job pinned and
 * one finding. The MCP layer derives it from the job's bearer token, so no ask tool takes a PR, commit or finding
 * argument, and a token resolves to an {@code AskScope} or a {@link ReviewScope}, never both.
 *
 * @param job the {@code ASK} job
 * @param pr the finding's PR
 * @param base the merge-base of {@code head}, the commit of {@code BASE} anchors
 * @param head the PR head the job pinned when it started, the commit of {@code HEAD} anchors
 * @param finding the finding the job answers about, the only one it may reply on or propose for
 * @param message the id (a ULID) of the user's thread message the job answers
 */
public record AskScope(JobId job, PrNumber pr, CommitSha base, CommitSha head, FindingKey finding, String message) {
    public AskScope {
        Checks.require(Ulid.isValid(message), "not a ULID: " + message);
    }

    /**
     * The same PR and commits as a {@link ReviewScope} with no previous ids, for the read and navigation tools an ask
     * shares with a review. Never a scope to submit with: an ask token reaches no {@code submit_*} tool.
     */
    public ReviewScope readScope() {
        return new ReviewScope(job, pr, base, head, Set.of());
    }
}
