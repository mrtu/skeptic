package dev.joao.skeptic.core.finding;

import java.util.List;

/**
 * Answer of {@link AskSink#reply} and {@link AskSink#propose}: accepted with the stored id, or rejected with errors the
 * agent can act on (fix-it messages in Skeptic's words).
 */
public sealed interface AskResult {
    /**
     * Stored.
     *
     * @param id the reply's message id or the proposal's edit id, a ULID
     */
    record Accepted(String id) implements AskResult {}

    /** Not stored, and not counted against the job's limits. */
    record Rejected(List<String> errors) implements AskResult {
        public Rejected {
            errors = List.copyOf(errors);
        }
    }
}
