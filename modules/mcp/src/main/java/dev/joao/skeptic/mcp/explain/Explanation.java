package dev.joao.skeptic.mcp.explain;

import java.util.List;

/**
 * What an explanation's agent submitted through {@code submit_explanation} (AI-9), after the tool dropped every
 * summary and note it could not key: a summary per story and a note per stage, in the order given. Every text is the
 * model's, untrusted: shown as text, never as HTML, and it never changes a finding or the overlay.
 *
 * @param stories the summaries kept, at most one per story
 * @param dropped how many summaries and notes were dropped
 * @param droppedReasons why, at most {@link #MAX_REASONS}, in Skeptic's words with the agent's keys quoted
 */
public record Explanation(List<Story> stories, int dropped, List<String> droppedReasons) {
    /** The most reasons kept. */
    public static final int MAX_REASONS = 20;

    public Explanation {
        stories = List.copyOf(stories);
        droppedReasons = List.copyOf(droppedReasons.subList(0, Math.min(droppedReasons.size(), MAX_REASONS)));
        if (dropped < 0) {
            throw new IllegalArgumentException("negative dropped count: " + dropped);
        }
    }

    /** How many stage notes were kept, over every story. */
    public int notes() {
        return stories.stream().mapToInt(s -> s.stageNotes().size()).sum();
    }

    /**
     * One story's explanation.
     *
     * @param story the story id, such as {@code S1}
     * @param flowSummary one paragraph on the flow and what the PR changes in it
     * @param stageNotes notes on the story's stages, each keyed by a symbol id of its tree, at most one per symbol
     */
    public record Story(String story, String flowSummary, List<StageNote> stageNotes) {
        public Story {
            stageNotes = List.copyOf(stageNotes);
        }
    }

    /** A note on one stage of a story: what the symbol does in the flow and what the PR changes there. */
    public record StageNote(String symbol, String note) {}
}
