package dev.joao.skeptic.graph;

/**
 * Bounds on the work a {@link GraphCodeIntel} query may do, so a hot symbol in a large index cannot make a
 * query unbounded. A query that reaches a bound says so ({@code truncated}) rather than answering as if complete.
 *
 * @param maxDepth the largest caller depth or path length a query explores. Larger requests are clamped to it
 * @param maxResults the most items one query returns (callers, callees, references, overrides, paths, diff edges)
 * @param maxNodes the most symbols one path search visits before it stops
 * @param maxEdges the most distinct edges one graph diff reads from both commits before it stops
 */
public record GraphLimits(int maxDepth, int maxResults, int maxNodes, int maxEdges) {
    /** 16 levels, 1,000 results, 100,000 visited symbols, 2,000,000 diff edges. */
    public static final GraphLimits DEFAULT = new GraphLimits(16, 1_000, 100_000);

    public GraphLimits {
        if (maxDepth < 1 || maxResults < 1 || maxNodes < 1 || maxEdges < 1) {
            throw new IllegalArgumentException("limits must be positive: depth " + maxDepth + ", results " + maxResults
                    + ", nodes " + maxNodes + ", edges " + maxEdges);
        }
    }

    /** The given limits, with the default of 2,000,000 diff edges. */
    public GraphLimits(int maxDepth, int maxResults, int maxNodes) {
        this(maxDepth, maxResults, maxNodes, 2_000_000);
    }
}
