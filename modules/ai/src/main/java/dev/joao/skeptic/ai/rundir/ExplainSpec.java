package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * What an explanation's run directory is built from (AI-9, {@code docs/design/explain-mode.md} §7, §7.1): the PR's
 * stories as call trees, the changed hunks inside each story's symbols, the overlay entries for those symbols and the
 * review's findings and hints on each story, which the builder writes into {@code work/context/} as data, and the MCP
 * endpoint with the job's explain token.
 *
 * <p>Every text in it comes from the PR, the index, the overlay or earlier runs, and is untrusted: the builder cleans
 * it, cuts it at its bounds, quotes it in fences and counts what it leaves out. Symbol ids are untrusted too: the
 * agent names them back in {@code submit_explanation}, which checks each against its story.
 *
 * @param pr the PR
 * @param head the PR head the job pinned
 * @param base the merge-base of {@code head}
 * @param runRoot {@code ~/.skeptic/runs/<job-id>}, absolute
 * @param mcpUrl Skeptic's MCP endpoint
 * @param mcpToken the job's explain token, scoped to this PR. Written to {@code control/mcp.json} only
 * @param stories the stories in reading order
 */
public record ExplainSpec(
        PrNumber pr,
        CommitSha head,
        CommitSha base,
        Path runRoot,
        String mcpUrl,
        String mcpToken,
        List<Story> stories) {
    public ExplainSpec {
        stories = List.copyOf(stories);
        if (!runRoot.isAbsolute()) {
            throw new IllegalArgumentException("runRoot must be absolute: " + runRoot);
        }
        if (mcpUrl.isBlank() || mcpToken.isBlank()) {
            throw new IllegalArgumentException("an explanation needs its MCP endpoint and token");
        }
    }

    /**
     * One story: a flow through the PR.
     *
     * @param id {@code S1}, {@code S2}, the id {@code submit_explanation} keys its summary by
     * @param kind {@code ENTRY_POINT}, {@code CROSS_CUTTING} or {@code NOT_ON_PATH}
     * @param title the entry point's display name, the cross-cutting note or the layer. Untrusted
     * @param nodes the call tree, flat in preorder
     * @param notes what limits the story, from the plan. Untrusted
     * @param review the review's findings and hints placed on the story
     */
    public record Story(
            String id, String kind, String title, List<Node> nodes, List<String> notes, List<ReviewItem> review) {
        public Story {
            nodes = List.copyOf(nodes);
            notes = List.copyOf(notes);
            review = List.copyOf(review);
        }
    }

    /**
     * One node of a story's tree.
     *
     * @param depth from 0 at the root
     * @param symbol the symbol id, absent for a folded run or a files node
     * @param label the short name, {@code "3 calls"} or the files. Untrusted
     * @param signature the symbol's declaration line at the head, when the index has it. Untrusted
     * @param changed true when the PR changed the symbol
     * @param changeKinds how it changed, such as {@code body}
     * @param hunks the diff hunks inside the symbol, for a changed symbol
     * @param overlay the overlay entries for the symbol
     */
    public record Node(
            int depth,
            Optional<String> symbol,
            String label,
            Optional<String> signature,
            boolean changed,
            List<String> changeKinds,
            List<Hunk> hunks,
            List<OverlayItem> overlay) {
        public Node {
            changeKinds = List.copyOf(changeKinds);
            hunks = List.copyOf(hunks);
            overlay = List.copyOf(overlay);
            if (depth < 0) {
                throw new IllegalArgumentException("negative depth: " + depth);
            }
        }
    }

    /**
     * One diff hunk inside a symbol.
     *
     * @param path the file. Untrusted
     * @param header the {@code @@ -a,b +c,d @@} line
     * @param lines the hunk's lines, each starting with {@code +}, {@code -} or a space. Untrusted
     */
    public record Hunk(String path, String header, List<String> lines) {
        public Hunk {
            lines = List.copyOf(lines);
        }
    }

    /**
     * One overlay entry.
     *
     * @param module the overlay module
     * @param kind the overlay's kind, such as {@code contract}
     * @param text the entry. Untrusted
     * @param stale true when the file changed since the module's overlay commit
     */
    public record OverlayItem(String module, String kind, String text, boolean stale) {}

    /**
     * A finding or hint of the review placed on the story.
     *
     * @param kind {@code finding} or the hint's kind, such as {@code intent}
     * @param label the finding's id and severity, or the hint's kind
     * @param symbol the node it sits on, empty for one under the story's "Elsewhere"
     * @param text its title or text. Untrusted
     */
    public record ReviewItem(String kind, String label, Optional<String> symbol, String text) {}
}
