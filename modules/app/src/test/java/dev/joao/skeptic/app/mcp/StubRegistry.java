package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A registry of hand-written handlers for transport tests. Records the scope of every call. */
final class StubRegistry implements ToolRegistry {

    private final Map<String, ToolHandler> handlers = new LinkedHashMap<>();
    final List<ReviewScope> scopes = new CopyOnWriteArrayList<>();

    StubRegistry with(String name, ToolHandler handler) {
        handlers.put(name, handler);
        return this;
    }

    @Override
    public void register(String name, JsonNode inputSchema, JsonNode outputSchema, ToolHandler handler) {
        handlers.put(name, handler);
    }

    @Override
    public Set<String> listTools() {
        return Set.copyOf(handlers.keySet());
    }

    @Override
    public ToolResult call(ReviewScope scope, String toolName, JsonNode args) {
        scopes.add(scope);
        return handlers.get(toolName).execute(scope, args);
    }

    @Override
    public Optional<JsonNode> getInputSchema(String toolName) {
        return Optional.of(JsonMapper.builder().build().createObjectNode().put("type", "object"));
    }

    @Override
    public Optional<JsonNode> getOutputSchema(String toolName) {
        return Optional.empty();
    }
}
