package dev.joao.skeptic.mcp.explain;

import dev.joao.skeptic.core.model.CodeRef;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What an explanation's agent submitted through {@code submit_explanation} (AI-9), after the tool dropped every
 * summary and note it could not key: a summary per story and a note per stage, in the order given. Every text is the
 * model's, untrusted: shown as text, never as HTML, and it never changes a finding or the overlay.
 *
 * <p>REF-4 adds, additively: a stage note may sit on one call of its symbol ({@link StageEdge}), and the texts may cite
 * code as {@code [[n]]}, {@code n} the 1-based position of a ref in the agent's {@code refs}. Only refs that resolved
 * at the pinned commits are kept ({@link Citation}), each as a {@code CodeRef} Skeptic built from the index and the
 * files, never from the agent's text. A marker whose number has no citation was dropped.
 *
 * @param stories the summaries kept, at most one per story
 * @param dropped how many summaries and notes were dropped
 * @param droppedReasons why, at most {@link #MAX_REASONS}, in Skeptic's words with the agent's keys quoted
 * @param refs the citations kept, in the order given, each with a distinct number
 * @param refsDropped how many refs and stage-note edges were dropped because they did not resolve
 */
public record Explanation(
        List<Story> stories, int dropped, List<String> droppedReasons, List<Citation> refs, int refsDropped) {
    /** The most reasons kept. */
    public static final int MAX_REASONS = 20;

    /** The most refs one explanation cites. */
    public static final int MAX_REFS = 50;

    public Explanation {
        stories = List.copyOf(stories);
        droppedReasons = List.copyOf(droppedReasons.subList(0, Math.min(droppedReasons.size(), MAX_REASONS)));
        refs = List.copyOf(refs);
        if (dropped < 0 || refsDropped < 0) {
            throw new IllegalArgumentException("negative dropped count: " + dropped + ", " + refsDropped);
        }
        if (refs.size() > MAX_REFS) {
            throw new IllegalArgumentException("more than " + MAX_REFS + " refs: " + refs.size());
        }
        Set<Integer> numbers = new HashSet<>();
        for (Citation c : refs) {
            if (!numbers.add(c.n())) {
                throw new IllegalArgumentException("ref " + c.n() + " twice");
            }
        }
    }

    /** An explanation without refs, as AI-9 kept it. */
    public Explanation(List<Story> stories, int dropped, List<String> droppedReasons) {
        this(stories, dropped, droppedReasons, List.of(), 0);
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

    /**
     * A note on one stage of a story: what the symbol does in the flow and what the PR changes there.
     *
     * @param edge the call of {@code symbol} the note sits on, when the agent gave one that resolved
     */
    public record StageNote(String symbol, String note, Optional<StageEdge> edge) {
        public StageNote(String symbol, String note) {
            this(symbol, note, Optional.empty());
        }
    }

    /**
     * A call a stage note sits on, as the index has it at the explanation's head.
     *
     * @param callee the called symbol's id
     * @param path the caller's file
     * @param line the call's line
     * @param confidence {@code RESOLVED}, {@code DISPATCH} or {@code NAME}, as the index had the edge
     */
    public record StageEdge(String callee, String path, int line, String confidence) {
        public StageEdge {
            if (line < 1) {
                throw new IllegalArgumentException("a call's line is 1-based: " + line);
            }
        }
    }

    /**
     * A citation that resolved.
     *
     * @param n its number in the texts, {@code [[n]]}: its 1-based position in the agent's list of citations
     * @param ref where it points, built by Skeptic
     */
    public record Citation(int n, CodeRef ref) {
        public Citation {
            if (n < 1 || n > MAX_REFS) {
                throw new IllegalArgumentException("a ref number is 1 to " + MAX_REFS + ": " + n);
            }
        }
    }
}
