package dev.joao.skeptic.workflows.annotation;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Side;
import java.util.Optional;

/**
 * Where GitHub has one review thread of a synced head, as the snapshot JSON sync keeps says.
 *
 * @param threadId the snapshot's id, {@code thread-<n>} by position
 * @param outdated GitHub marks it outdated: its line is the original one, on a commit the snapshot does not name
 * @param commit GitHub's commit for the thread's line, when {@code pr_context.sh} printed it
 * @param side GitHub's side, when {@code pr_context.sh} printed it
 */
public record ThreadPosition(String threadId, boolean outdated, Optional<CommitSha> commit, Optional<Side> side) {}
