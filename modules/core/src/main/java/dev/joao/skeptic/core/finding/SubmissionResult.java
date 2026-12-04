package dev.joao.skeptic.core.finding;

import java.util.List;

/** Accepted with the stored key, or rejected with errors the agent can fix and resubmit. */
public sealed interface SubmissionResult {
    record Accepted(String key) implements SubmissionResult {}

    record Rejected(List<String> errors) implements SubmissionResult {
        public Rejected {
            errors = List.copyOf(errors);
        }
    }
}
