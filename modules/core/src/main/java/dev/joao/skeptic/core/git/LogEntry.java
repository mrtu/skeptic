package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.CommitSha;
import java.time.Instant;

/**
 * A commit from {@code git log}.
 *
 * @param commit commit SHA
 * @param author commit author name
 * @param timestamp commit timestamp
 * @param summary commit summary (first line of message)
 */
public record LogEntry(CommitSha commit, String author, Instant timestamp, String summary) {}
