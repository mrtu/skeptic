package dev.joao.skeptic.graph;

import java.time.Duration;

/**
 * Bounds on the work a {@link GraphCodeIntel} query may do, so a hot symbol in a large index cannot make a
 * query unbounded. A query that reaches a bound says so ({@code truncated}) rather than answering as if complete.
 *
 * @param maxDepth the largest caller depth or path length a query explores. Larger requests are clamped to it
 * @param maxResults the most items one query returns (callers, callees, references, overrides, paths, diff edges)
 * @param maxNodes the most symbols one path search visits before it stops
 * @param maxEdges the most distinct edges one graph diff reads from both commits before it stops
 * @param maxTime the longest a caller search, a path search or a graph diff runs before it stops, cut (wave M3b review,
 *     N20-2): a REST request is never interrupted, and a tool call that timed out must not read on to the end
 */
public record GraphLimits(int maxDepth, int maxResults, int maxNodes, int maxEdges, Duration maxTime) {
    /** The default time of a search: within the MCP transport's 30 s call timeout, with room for the answer. */
    public static final Duration DEFAULT_MAX_TIME = Duration.ofSeconds(20);

    /**
     * The path depth a caller asks for when the user did not choose one (DESIGN §6.4), as the REST API and the
     * {@code paths_to_entry_points} tool default to. A node at that depth is expanded by a further search from it.
     */
    public static final int DEFAULT_PATH_DEPTH = 8;

    /** 16 levels, 1,000 results, 100,000 visited symbols, 2,000,000 diff edges, 20 seconds. */
    public static final GraphLimits DEFAULT = new GraphLimits(16, 1_000, 100_000);

    public GraphLimits {
        if (maxDepth < 1 || maxResults < 1 || maxNodes < 1 || maxEdges < 1) {
            throw new IllegalArgumentException("limits must be positive: depth " + maxDepth + ", results " + maxResults
                    + ", nodes " + maxNodes + ", edges " + maxEdges);
        }
        if (maxTime.isNegative() || maxTime.isZero()) {
            throw new IllegalArgumentException("the time limit must be positive: " + maxTime);
        }
    }

    /** The given limits, with the default time. */
    public GraphLimits(int maxDepth, int maxResults, int maxNodes, int maxEdges) {
        this(maxDepth, maxResults, maxNodes, maxEdges, DEFAULT_MAX_TIME);
    }

    /** The given limits, with the default of 2,000,000 diff edges and the default time. */
    public GraphLimits(int maxDepth, int maxResults, int maxNodes) {
        this(maxDepth, maxResults, maxNodes, 2_000_000);
    }
}
