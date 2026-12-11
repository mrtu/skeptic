package dev.joao.skeptic.mcp.internal.explain;

import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainToolRegistry;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * An {@link ExplainToolRegistry} over a {@link ToolRegistry} whose handlers are bound to one {@link ExplainScope}. The
 * read tools get the scope's {@link ExplainScope#readScope()}, which has the same PR and commits and no previous ids.
 * A call with another scope reaches no handler.
 */
public final class BoundExplainRegistry implements ExplainToolRegistry {
    private final ExplainScope scope;
    private final ToolRegistry tools;

    public BoundExplainRegistry(ExplainScope scope, ToolRegistry tools) {
        this.scope = scope;
        this.tools = tools;
    }

    @Override
    public ExplainScope scope() {
        return scope;
    }

    @Override
    public Set<String> listTools() {
        return tools.listTools();
    }

    @Override
    public ToolResult call(ExplainScope caller, String toolName, JsonNode args) {
        if (!scope.equals(caller)) {
            return ToolResult.error("forbidden", "This token is not valid for these tools. Nothing was read or stored");
        }
        if (!tools.listTools().contains(toolName)) {
            // The name comes from the agent: quoted, never interpolated
            return ToolResult.error(
                    "tool_not_found", "No tool " + Quoted.of(toolName) + " in this run. The tools are the ones listed");
        }
        return tools.call(scope.readScope(), toolName, args);
    }

    @Override
    public Optional<JsonNode> getInputSchema(String toolName) {
        return tools.getInputSchema(toolName);
    }

    @Override
    public Optional<JsonNode> getOutputSchema(String toolName) {
        return tools.getOutputSchema(toolName);
    }
}
