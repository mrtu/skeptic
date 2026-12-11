package dev.joao.skeptic.core.plan;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;

/**
 * One flow through the PR for Explain mode ({@code docs/design/explain-mode.md} §5, §7): an entry point reached by
 * changed code with the call tree down to every changed symbol, a cross-cutting symbol with the changed code under it,
 * or a layer's changed code that no entry point reaches.
 *
 * @param id {@code S1}, {@code S2} and so on, in story order
 * @param position from 1, the order a reader steps through the stories
 * @param kind what the story starts from
 * @param title the entry point's display name, the cross-cutting note, or {@code "Not on any path: <layer>"}.
 *     Untrusted: shown as text
 * @param entryPoint the entry point, for an {@link Kind#ENTRY_POINT} story
 * @param layer the layer, for a {@link Kind#NOT_ON_PATH} story
 * @param source where the tree comes from
 * @param steps the changed symbols in reading order: the tree's preorder, highest-risk branch first
 * @param units the review units holding the story's changed code, in step order, then file units
 * @param risk the highest risk among {@code units}
 * @param tree the call tree, flat in preorder
 * @param files changed files of a layer without a call graph, for a {@link Kind#NOT_ON_PATH} story
 * @param traced false for a story whose code was not traced through a call graph (non-Java files, or an index that
 *     could not answer)
 * @param notes what limits the story: a search cut at a limit, an index side not ready, a stale overlay flow
 */
public record Story(
        String id,
        int position,
        Kind kind,
        String title,
        Optional<EntryPointFact> entryPoint,
        Optional<String> layer,
        StorySource source,
        List<SymbolId> steps,
        List<String> units,
        double risk,
        List<StoryNode> tree,
        List<RepoPath> files,
        boolean traced,
        List<String> notes) {
    public Story {
        steps = List.copyOf(steps);
        units = List.copyOf(units);
        tree = List.copyOf(tree);
        files = List.copyOf(files);
        notes = List.copyOf(notes);
        if (position < 1) {
            throw new IllegalArgumentException("story positions start at 1: " + position);
        }
        if (entryPoint.isPresent() != (kind == Kind.ENTRY_POINT)) {
            throw new IllegalArgumentException("an entry point story, and only one, names its entry point: " + id);
        }
        if (layer.isPresent() != (kind == Kind.NOT_ON_PATH)) {
            throw new IllegalArgumentException("a not-on-any-path story, and only one, names its layer: " + id);
        }
    }

    /** What a story starts from. */
    public enum Kind {
        /** An entry point that reaches changed code. */
        ENTRY_POINT,
        /** A cross-cutting symbol (a GraphQL wrapper, a filter, an error handler) that is or runs changed code. */
        CROSS_CUTTING,
        /** A layer's changed code that no entry point reaches, or that has no call graph. */
        NOT_ON_PATH
    }
}
