package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the github_checks tool. Returns CI check runs from the sync snapshot.
 */
public final class GithubChecksHandler implements ToolHandler {
    private final PrSnapshots snapshots;
    private final ObjectMapper mapper;

    public GithubChecksHandler(PrSnapshots snapshots, ObjectMapper mapper) {
        this.snapshots = snapshots;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<PrSnapshot> pinned = Pinned.snapshot(snapshots, scope);
        if (pinned.isEmpty()) {
            return Pinned.noSnapshot(scope);
        }
        PrSnapshot snapshot = pinned.get();

        ObjectNode result = mapper.createObjectNode();
        ArrayNode checks = result.putArray("checks");

        for (CiCheck check : snapshot.context().ciChecks()) {
            ObjectNode checkNode = checks.addObject();
            checkNode.put("name", check.name());
            checkNode.put("conclusion", CiStatus.conclusion(check.status()));
            checkNode.put("status", CiStatus.runStatus(check.status()));
            // Sync records no details URL, so detailsUrl is omitted
        }

        return ToolResult.success(result);
    }
}
