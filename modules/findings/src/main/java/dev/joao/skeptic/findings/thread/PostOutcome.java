package dev.joao.skeptic.findings.thread;

import java.util.List;

/** The result of {@link Threads#post}: posted, or refused with reasons. A refusal stores nothing. */
public sealed interface PostOutcome {

    /** The message is stored. */
    record Posted(ThreadMessage message) implements PostOutcome {}

    /**
     * The message was refused.
     *
     * @param reasons one human-readable reason per problem, never empty
     */
    record Refused(Refusal refusal, List<String> reasons) implements PostOutcome {
        public Refused {
            reasons = List.copyOf(reasons);
            if (reasons.isEmpty()) {
                throw new IllegalArgumentException("a refusal needs a reason");
            }
        }
    }

    /** Why a message was refused. */
    enum Refusal {
        /** No such finding (404). */
        NOT_FOUND,
        /** Blank, too long, a user message without a name, a reply to no message of the thread (400). */
        INVALID,
        /** The thread has {@link Threads#MAX_MESSAGES} messages, or no room left for an answer: read-only (409). */
        THREAD_FULL
    }
}
