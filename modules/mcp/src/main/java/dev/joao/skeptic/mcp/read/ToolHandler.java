package dev.joao.skeptic.mcp.read;

import dev.joao.skeptic.core.finding.ReviewScope;
import tools.jackson.databind.JsonNode;

/**
 * A handler for one MCP read tool. Receives validated arguments and returns a result.
 *
 * <p>Arguments have been validated against the input schema before this is called.
 * The handler should return structured data matching the output schema.
 *
 * @see ToolRegistry
 */
@FunctionalInterface
public interface ToolHandler {
    /**
     * Executes the tool with the given arguments, scoped to a review job.
     *
     * @param scope the review scope this tool call is authorized for
     * @param args validated arguments as a JSON object
     * @return the tool result, either success with data or an error
     */
    ToolResult execute(ReviewScope scope, JsonNode args);
}
