package dev.joao.skeptic.findings.draft;

import java.util.List;

/** What {@link ReviewDrafts#regenerate} did. */
public sealed interface Regeneration {
    /**
     * The agent's parts rebuilt.
     *
     * @param changed what the review changed: {@code body}, {@code event} or a comment's id (added, rebuilt or
     *     removed), the parts the user's edit kept included
     * @param kept the parts of {@code changed} the review changed but the user's edit kept: the draft still has the
     *     user's text, and {@link ReviewDraft#generatedBody()} the agent's new body (wave UXa review, UX5-3)
     * @param dropped the ids of comments the review added that did not fit: the draft held {@link
     *     ReviewDrafts#COMMENTS_MAX} already, GitHub's most for one review (wave UXb review)
     */
    record Regenerated(ReviewDraft draft, List<String> changed, List<String> kept, List<String> dropped)
            implements Regeneration {
        public Regenerated {
            changed = List.copyOf(changed);
            kept = List.copyOf(kept);
            dropped = List.copyOf(dropped);
        }

        /** Nothing left out. */
        public Regenerated(ReviewDraft draft, List<String> changed, List<String> kept) {
            this(draft, changed, kept, List.of());
        }

        /** Nothing kept against the review. */
        public Regenerated(ReviewDraft draft, List<String> changed) {
            this(draft, changed, List.of());
        }
    }

    /** The draft was saved since it was read: nothing changed, {@code current} is the draft as it is now. */
    record Conflict(ReviewDraft current) implements Regeneration {}

    /** The PR has no promoted review file to generate from: nothing changed. */
    record NoReview() implements Regeneration {}

    /** The PR was never synced. */
    record NotSynced() implements Regeneration {}
}
