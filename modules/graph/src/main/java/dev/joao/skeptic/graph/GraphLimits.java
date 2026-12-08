package dev.joao.skeptic.graph;

/**
 * Bounds on the work a {@link GraphCodeIntel} query may do, so a hot symbol in a large index cannot make a
 * query unbounded.
 *
 * @param maxDepth the largest caller depth or path length a query explores. Larger requests are clamped to it
 * @param maxResults the most items one query returns (callers, callees, references, overrides, paths)
 * @param maxNodes the most symbols one path search visits before it stops
 */
public record GraphLimits(int maxDepth, int maxResults, int maxNodes) {
    /** 16 levels, 1,000 results, 100,000 visited symbols. */
    public static final GraphLimits DEFAULT = new GraphLimits(16, 1_000, 100_000);

    public GraphLimits {
        if (maxDepth < 1 || maxResults < 1 || maxNodes < 1) {
            throw new IllegalArgumentException(
                    "limits must be positive: depth " + maxDepth + ", results " + maxResults + ", nodes " + maxNodes);
        }
    }
}
