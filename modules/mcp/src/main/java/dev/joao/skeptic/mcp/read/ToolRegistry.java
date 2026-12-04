package dev.joao.skeptic.mcp.read;

import dev.joao.skeptic.core.finding.ReviewScope;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Registry of MCP tools, mapping names to handlers with their schemas (DESIGN §8.1).
 *
 * <p>Tools are registered at startup from {@code contracts/mcp-tools.json}.
 * Arguments are validated against the input schema before the handler runs.
 * Schema errors become tool errors the agent can read.
 *
 * <p>Implementation: {@code ToolRegistryImpl}.
 */
public interface ToolRegistry {
    /**
     * Registers a tool with its handler.
     *
     * @param name tool name
     * @param inputSchema JSON schema for the input arguments
     * @param outputSchema JSON schema for the output (for documentation and conformance tests)
     * @param handler the handler to invoke
     */
    void register(String name, JsonNode inputSchema, JsonNode outputSchema, ToolHandler handler);

    /**
     * Lists all registered tool names.
     */
    Set<String> listTools();

    /**
     * Calls a tool with the given arguments, scoped to a review job.
     *
     * @param scope the review scope authorizing this call
     * @param toolName the tool to call
     * @param args the arguments as a JSON object
     * @return the tool result, or an error if the tool doesn't exist or arguments are invalid
     */
    ToolResult call(ReviewScope scope, String toolName, JsonNode args);

    /**
     * Gets the input schema for a tool.
     */
    Optional<JsonNode> getInputSchema(String toolName);

    /**
     * Gets the output schema for a tool.
     */
    Optional<JsonNode> getOutputSchema(String toolName);
}
