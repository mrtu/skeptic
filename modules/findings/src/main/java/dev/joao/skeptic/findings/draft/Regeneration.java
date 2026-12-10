package dev.joao.skeptic.findings.draft;

import java.util.List;

/** What {@link ReviewDrafts#regenerate} did. */
public sealed interface Regeneration {
    /**
     * The agent's parts rebuilt.
     *
     * @param changed what changed: {@code body}, {@code event} or a comment's id (added, rebuilt or removed)
     */
    record Regenerated(ReviewDraft draft, List<String> changed) implements Regeneration {
        public Regenerated {
            changed = List.copyOf(changed);
        }
    }

    /** The draft was saved since it was read: nothing changed, {@code current} is the draft as it is now. */
    record Conflict(ReviewDraft current) implements Regeneration {}

    /** The PR has no promoted review file to generate from: nothing changed. */
    record NoReview() implements Regeneration {}

    /** The PR was never synced. */
    record NotSynced() implements Regeneration {}
}
