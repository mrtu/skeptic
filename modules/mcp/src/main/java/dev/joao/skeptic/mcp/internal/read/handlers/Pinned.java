package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;

/**
 * Snapshot lookup at the review's pinned head only. There is no fallback to another head of the PR (wave 2a
 * review, MCP-1 M6): data from another head would describe commits the review is not about.
 */
final class Pinned {
    private Pinned() {}

    static Optional<PrSnapshot> snapshot(PrSnapshots snapshots, ReviewScope scope) {
        return snapshots.at(scope.pr(), scope.head());
    }

    static ToolResult noSnapshot(ReviewScope scope) {
        return ToolResult.error(
                "not_found",
                "No sync snapshot for PR " + scope.pr() + " at this review's head "
                        + scope.head().hex() + ". The data is not available for this review");
    }
}
