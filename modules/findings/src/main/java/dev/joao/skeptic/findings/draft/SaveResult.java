package dev.joao.skeptic.findings.draft;

import java.util.List;

/** What {@link ReviewDrafts#save} did. */
public sealed interface SaveResult {
    /** Stored, with the new version. */
    record Saved(ReviewDraft draft) implements SaveResult {}

    /** The draft was saved since it was read: nothing stored, {@code current} is the draft as it is now. */
    record Conflict(ReviewDraft current) implements SaveResult {}

    /** Over the limits or not at the PR's lines: nothing stored. One line per reason, which may quote the input. */
    record Invalid(List<String> errors) implements SaveResult {
        public Invalid {
            errors = List.copyOf(errors);
        }
    }

    /** The PR was never synced. */
    record NotSynced() implements SaveResult {}
}
