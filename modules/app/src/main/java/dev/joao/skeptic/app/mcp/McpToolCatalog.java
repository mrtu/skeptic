package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code tools/list} entries: every tool in the registry, in the contract's order, with the contract's
 * description and the schemas the registry validates against ({@code contracts/mcp-tools.json}, packaged by the
 * {@code mcp} module as {@code mcp/mcp-tools.json}).
 */
public final class McpToolCatalog {

    private static final String CONTRACT = "mcp/mcp-tools.json";

    private final String serverName;
    private final String serverVersion;
    private final Map<String, String> descriptions;

    private McpToolCatalog(String serverName, String serverVersion, Map<String, String> descriptions) {
        this.serverName = serverName;
        this.serverVersion = serverVersion;
        this.descriptions = descriptions;
    }

    /** Reads the contract from the classpath. */
    public static McpToolCatalog fromContract(ObjectMapper mapper) {
        try (InputStream in = McpToolCatalog.class.getClassLoader().getResourceAsStream(CONTRACT)) {
            if (in == null) {
                throw new IllegalStateException(CONTRACT + " is not on the classpath");
            }
            return of(mapper.readTree(in));
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + CONTRACT, e);
        }
    }

    static McpToolCatalog of(JsonNode contract) {
        Map<String, String> descriptions = new LinkedHashMap<>();
        for (JsonNode tool : contract.path("tools")) {
            descriptions.put(
                    tool.path("name").asString(), tool.path("description").asString());
        }
        return new McpToolCatalog(
                contract.path("server").asString("skeptic"),
                contract.path("version").asString("0"),
                descriptions);
    }

    public String serverName() {
        return serverName;
    }

    public String serverVersion() {
        return serverVersion;
    }

    /**
     * Fails when the registry has a tool the contract doesn't describe, so nothing undocumented is ever served.
     */
    public void requireDescribed(ToolRegistry registry) {
        requireDescribed(registry.listTools());
    }

    /** Fails when a tool served is one the contract doesn't describe: for an ask job's tools too (THR-5). */
    public void requireDescribed(Set<String> served) {
        Set<String> unknown = new java.util.TreeSet<>(served);
        unknown.removeAll(descriptions.keySet());
        if (!unknown.isEmpty()) {
            throw new IllegalStateException("registry tools missing from " + CONTRACT + ": " + unknown);
        }
    }

    /** The MCP tool definitions of the registry's tools. */
    public List<ObjectNode> describe(ToolRegistry registry, ObjectMapper mapper) {
        return describe(registry.listTools(), registry::getInputSchema, registry::getOutputSchema, mapper);
    }

    /** The MCP tool definitions of the tools served, with the schemas they are validated against. */
    public List<ObjectNode> describe(
            Set<String> registered,
            Function<String, Optional<JsonNode>> inputSchema,
            Function<String, Optional<JsonNode>> outputSchema,
            ObjectMapper mapper) {
        List<ObjectNode> tools = new ArrayList<>();
        descriptions.forEach((name, description) -> {
            if (!registered.contains(name)) {
                return;
            }
            ObjectNode tool = mapper.createObjectNode();
            tool.put("name", name);
            tool.put("description", description);
            tool.set("inputSchema", inputSchema.apply(name).orElseThrow().deepCopy());
            outputSchema.apply(name).ifPresent(schema -> tool.set("outputSchema", schema.deepCopy()));
            tools.add(tool);
        });
        return tools;
    }
}
