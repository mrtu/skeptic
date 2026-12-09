package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import tools.jackson.databind.JsonNode;

/** A tool whose data arrives in a later milestone: it answers {@code not_available} and reads nothing. */
public final class NotYetHandler implements ToolHandler {
    private final String tool;

    public NotYetHandler(String tool) {
        this.tool = tool;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        return ToolResult.error(
                "not_available",
                tool + " is not available yet in this Skeptic build. This is not an empty result: use the other"
                        + " tools instead");
    }
}
