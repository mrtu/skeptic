package dev.joao.skeptic.mcp.read;

import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.internal.read.handlers.*;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Factory for creating a fully configured tool registry with all read tools (DESIGN §8.1).
 */
public final class ReadTools {
    private ReadTools() {}

    /**
     * Creates a tool registry with all read tools registered.
     *
     * @param snapshots PR snapshot store
     * @param factsStore facts store
     * @param git git objects reader
     * @param mapper Jackson object mapper for JSON handling
     * @return configured registry
     */
    public static ToolRegistry createRegistry(
            PrSnapshots snapshots, FactsStore factsStore, GitObjects git, ObjectMapper mapper) {
        ToolRegistry registry = new ToolRegistryImpl();

        // Load schemas from contracts/mcp-tools.json
        JsonNode mcpTools = loadMcpToolsContract(mapper);
        JsonNode tools = mcpTools.get("tools");

        // Register each tool owned by MCP-1
        for (JsonNode toolDef : tools) {
            String name = toolDef.get("name").stringValue();
            JsonNode inputSchema = toolDef.get("inputSchema");
            JsonNode outputSchema = toolDef.get("outputSchema");

            createHandler(name, snapshots, factsStore, git, mapper)
                    .ifPresent(handler -> registry.register(name, inputSchema, outputSchema, handler));
        }

        return registry;
    }

    private static JsonNode loadMcpToolsContract(ObjectMapper mapper) {
        try (InputStream in = ReadTools.class.getClassLoader().getResourceAsStream("mcp/mcp-tools.json")) {
            if (in == null) {
                throw new IllegalStateException("mcp-tools.json not found in classpath");
            }
            return mapper.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load mcp-tools.json", e);
        }
    }

    private static Optional<ToolHandler> createHandler(
            String toolName, PrSnapshots snapshots, FactsStore factsStore, GitObjects git, ObjectMapper mapper) {
        ToolHandler handler = switch (toolName) {
            case "github_pr" -> new GithubPrHandler(snapshots, mapper);
            case "github_threads" -> new GithubThreadsHandler(snapshots, mapper);
            case "github_checks" -> new GithubChecksHandler(snapshots, mapper);
            case "ci_log" -> new CiLogHandler(snapshots, mapper);
            case "linear_issue" -> new LinearIssueHandler(mapper);
            case "facts" -> new FactsHandler(factsStore, mapper);
            case "source" -> new SourceHandler(git, mapper);
            case "grep" -> new GrepHandler(git, mapper);
            case "history" -> new HistoryHandler(git, mapper);
            default -> null; // Tools not owned by MCP-1
        };
        return Optional.ofNullable(handler);
    }
}
