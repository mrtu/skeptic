package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Handler for the linear_issue tool.
 * Currently stubbed as not available until Linear issue data is added to PrContext.
 */
public final class LinearIssueHandler implements ToolHandler {
    @SuppressWarnings("UnusedVariable")
    private final ObjectMapper mapper;

    public LinearIssueHandler(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        // Stubbed: Linear issue data not yet in PrContext
        return ToolResult.error(
                "not_available",
                "Linear issue data not yet available",
                "This tool will be implemented when Linear issue details are added to the PR snapshot");
    }
}
