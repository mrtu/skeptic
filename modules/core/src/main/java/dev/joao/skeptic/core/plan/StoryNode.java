package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * One node of a story's call tree. A story's nodes are listed flat in preorder: a node's children follow it, the
 * highest-risk branch first, each naming its parent.
 *
 * @param index the node's place in the story's list, from 0
 * @param parent the parent's index, absent for the root
 * @param kind what the node stands for
 * @param symbol the method or entry point, absent for a {@link Kind#FOLDED} run and a {@link Kind#FILES} node
 * @param label for display: the entry point's display name, the symbol's short name, {@code "3 calls"} for a fold, or
 *     the cross-cutting note. Names come from the code, so they are untrusted and shown as text
 * @param changed true when the PR changed the symbol
 * @param changeKinds how it changed, in lower case as DESIGN §6.3 names them ({@code body}, {@code signature}), empty
 *     when unchanged. For a {@link Kind#FILES} node, its files' statuses ({@code added}, {@code modified})
 * @param unit the review unit holding the changed symbol or files
 * @param edge how sure the edge from the parent is, absent for the root
 * @param via for a dispatch edge, the method the parent actually calls
 * @param folded the unchanged symbols a {@link Kind#FOLDED} node stands for, from the top down
 * @param wraps for a {@link Kind#CROSS_CUTTING} node, how many entry points it applies to
 * @param overlay true when an overlay flow holds the node. In a {@link StorySource#BOTH} story, a node without it is
 *     "not in the overlay"
 */
public record StoryNode(
        int index,
        OptionalInt parent,
        Kind kind,
        Optional<SymbolId> symbol,
        String label,
        boolean changed,
        List<String> changeKinds,
        Optional<String> unit,
        Optional<EdgeProvenance> edge,
        Optional<SymbolId> via,
        List<SymbolId> folded,
        OptionalInt wraps,
        boolean overlay) {
    public StoryNode {
        changeKinds = List.copyOf(changeKinds);
        folded = List.copyOf(folded);
        if (index < 0) {
            throw new IllegalArgumentException("negative node index: " + index);
        }
        if (parent.isPresent() && parent.getAsInt() >= index) {
            throw new IllegalArgumentException("a parent comes before its child: " + parent + " at " + index);
        }
        if (parent.isPresent() != edge.isPresent()) {
            throw new IllegalArgumentException("every node but the root has an edge from its parent: " + index);
        }
    }

    /** What a node stands for. */
    public enum Kind {
        /** The entry point the story starts from. */
        ENTRY_POINT,
        /** A method on the way, changed or not. */
        CALL,
        /** A run of more than two unchanged calls, folded into one node. */
        FOLDED,
        /** A wrapper, filter or error handler that applies to many entry points, never expanded into them. */
        CROSS_CUTTING,
        /** The changed files of a layer that has no call graph, in a "not on any path" story. */
        FILES
    }
}
