package dev.joao.skeptic.core.overlay;

import dev.joao.skeptic.core.job.JobId;
import java.util.Optional;

/**
 * A proposed overlay change.
 *
 * @param job the job that proposed it, absent for one the user drew in the UI
 * @param payloadJson the tool input as JSON, validated against {@code contracts/mcp-tools.json}
 */
public record OverlayProposal(Optional<JobId> job, ProposalKind kind, String module, String payloadJson) {}
