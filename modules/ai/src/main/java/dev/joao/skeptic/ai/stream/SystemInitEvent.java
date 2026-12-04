package dev.joao.skeptic.ai.stream;

import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * system/init event from stream-json.
 *
 * <p>Carries tools, skills, MCP servers, model, permission mode and other configuration.
 */
public record SystemInitEvent(
        long offset,
        int length,
        JsonNode rawJson,
        String sessionId,
        List<String> tools,
        List<String> skills,
        List<McpServer> mcpServers,
        String model,
        String permissionMode)
        implements StreamEvent {

    public record McpServer(String name, String status, String source) {}
}
