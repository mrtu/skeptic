package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the github_pr tool. Returns PR metadata from the sync snapshot.
 */
public final class GithubPrHandler implements ToolHandler {
    private final PrSnapshots snapshots;
    private final ObjectMapper mapper;

    public GithubPrHandler(PrSnapshots snapshots, ObjectMapper mapper) {
        this.snapshots = snapshots;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        PrSnapshot snapshot = snapshots
                .at(scope.pr(), scope.head())
                .orElseGet(() -> snapshots.latest(scope.pr()).orElse(null));

        if (snapshot == null) {
            return ToolResult.error("not_found", "No snapshot found for PR " + scope.pr());
        }

        PrContext ctx = snapshot.context();
        ObjectNode result = mapper.createObjectNode();
        result.put("number", scope.pr().value());
        result.put("title", ctx.title());
        result.put("body", ctx.body());
        result.put("author", ctx.author());
        result.put("base", ctx.baseRef());
        result.put("head", scope.head().hex());

        // Stack info if present
        if (!ctx.stackParents().isEmpty()) {
            ObjectNode stack = result.putObject("stack");
            stack.put("parent", ctx.stackParents().get(0).value());
            // Children would come from scanning other PRs - omit for now
        }

        // CI summary
        long passing = ctx.ciChecks().stream()
                .filter(c -> "success".equals(c.status()))
                .count();
        long failing = ctx.ciChecks().stream()
                .filter(c -> "failure".equals(c.status()))
                .count();
        long pending = ctx.ciChecks().stream()
                .filter(c -> "pending".equals(c.status()))
                .count();

        ObjectNode ci = result.putObject("ci");
        ci.put("passing", passing);
        ci.put("failing", failing);
        ci.put("pending", pending);

        return ToolResult.success(result);
    }
}
