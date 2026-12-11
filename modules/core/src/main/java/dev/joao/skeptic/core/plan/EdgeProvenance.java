package dev.joao.skeptic.core.plan;

/**
 * How sure the edge into a story node is ({@code docs/design/explain-mode.md} §7): the design's {@code resolved},
 * {@code by-name} and {@code overlay}.
 */
public enum EdgeProvenance {
    /** The index resolved the call, directly or as a dispatch to an override (then the node names the {@code via}). */
    RESOLVED,
    /** The index matched the call by name only, a guess drawn dashed. */
    BY_NAME,
    /** Only an overlay flow says so: the index does not confirm it, so it is drawn dashed. */
    OVERLAY
}
