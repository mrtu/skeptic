package dev.joao.skeptic.findings.thread;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import java.util.List;
import java.util.Optional;

/**
 * The conversation on each finding (finding-threads §1): the user's messages, the agent's replies and Skeptic's own,
 * stored by Skeptic only. Never posted, never written into the review file.
 *
 * <ul>
 *   <li>Append-only: no edit, no delete, enforced by the database. A thread whose draft was discarded stays readable.
 *   <li>Bounds: {@link #MAX_MESSAGES} messages, then the thread is read-only. A user message needs room for its
 *       answer too, so every message in a thread can be answered. Text at most {@link #MAX_TEXT} code points
 *       ({@link #MAX_SYSTEM} for Skeptic's own), a user's attached {@code context} at most {@link #MAX_CONTEXT}.
 *   <li>Untrusted text: stored as given apart from control characters (line breaks and tabs kept). HTML, comments,
 *       bidi controls, zero-width characters and mentions are kept as written, for the client to render as text and
 *       markers.
 *   <li>Every post writes a {@code MESSAGE_POSTED} event in the finding's history.
 * </ul>
 *
 * <p>Implementation: {@code FindingsModule.threads}. Thread-safe: every post is one transaction.
 */
public interface Threads {
    /** The most messages one thread holds. */
    int MAX_MESSAGES = 200;

    /** The most code points of a user's or the agent's message. */
    int MAX_TEXT = 4_000;

    /** The most code points of Skeptic's own message. */
    int MAX_SYSTEM = 500;

    /** The most code points of the context a user message attaches. */
    int MAX_CONTEXT = 16_000;

    /**
     * Posts a message to the finding's thread.
     *
     * @param author the user (with their name), the agent or Skeptic
     * @param context pasted material, for a user message only
     * @param job the {@code ASK} job that wrote it or that it starts
     * @param head the PR head it is about
     * @param replyTo the id of the user message it answers, for an agent or system message
     */
    PostOutcome post(
            FindingKey finding,
            Author author,
            String text,
            Optional<String> context,
            Optional<JobId> job,
            Optional<CommitSha> head,
            Optional<String> replyTo);

    /** The finding's messages, oldest first, whether or not the finding still exists. */
    List<ThreadMessage> of(FindingKey finding);

    /** How many messages the finding's thread has. */
    int size(FindingKey finding);

    /** Whether the thread takes no more user messages: full, or its finding is gone. */
    boolean readOnly(FindingKey finding);
}
