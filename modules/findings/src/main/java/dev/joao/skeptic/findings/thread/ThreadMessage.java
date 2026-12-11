package dev.joao.skeptic.findings.thread;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.Optional;

/**
 * One message of a finding's thread (finding-threads §1, OpenAPI {@code ThreadMessage}). Append-only: never edited,
 * never deleted. {@code text} and {@code context} are untrusted, stored as given apart from control characters.
 *
 * @param id a ULID, the order within the thread
 * @param text Markdown, rendered with raw HTML off
 * @param context pasted material a user message attaches, shown as data
 * @param job the {@code ASK} job that wrote an agent message, or that a user message started
 * @param head the PR head the message was about
 * @param replyTo the user message an agent or system message answers
 */
public record ThreadMessage(
        String id,
        PrNumber pr,
        FindingKey finding,
        Author author,
        String text,
        Optional<String> context,
        Optional<JobId> job,
        Optional<CommitSha> head,
        Optional<String> replyTo,
        Instant createdAt) {}
