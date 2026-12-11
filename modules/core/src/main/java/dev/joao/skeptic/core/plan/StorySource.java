package dev.joao.skeptic.core.plan;

/** Where a story's call tree comes from ({@code docs/design/explain-mode.md} §7). */
public enum StorySource {
    /** The index's call graph alone: the shortest paths from the entry point to the changed code. */
    INDEX,
    /** The user's curated overlay flows alone. */
    OVERLAY,
    /** Overlay paths first, then the index paths the overlay does not cover. */
    BOTH
}
