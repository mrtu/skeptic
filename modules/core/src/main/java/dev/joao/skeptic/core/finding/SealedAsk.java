package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.job.JobId;
import java.util.List;
import java.util.Optional;

/**
 * What an {@code ASK} job left once {@link AskSink#seal sealed}: its reply, if it gave one, and its proposals in the
 * order they were made.
 *
 * @param job the sealed job
 * @param reply the job's last reply, absent when the agent gave none
 * @param proposals the job's accepted proposals, oldest first
 */
public record SealedAsk(JobId job, Optional<Reply> reply, List<Proposed> proposals) {
    public SealedAsk {
        proposals = List.copyOf(proposals);
    }

    /** The agent's reply as stored. */
    public record Reply(String id, String text) {}

    /** A proposal as stored, by its edit id. */
    public record Proposed(String id, ProposalKind kind) {}
}
