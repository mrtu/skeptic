package dev.joao.skeptic.mcp.internal.schema;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tool definitions of {@code contracts/mcp-tools.json}, which the build copies to {@code mcp/mcp-tools.json}
 * on the classpath. The one loader for the read and the submission tools.
 */
public final class ToolContract {
    /** Classpath location of the packaged contract. */
    public static final String RESOURCE = "mcp/mcp-tools.json";

    private ToolContract() {}

    /** Every tool definition by name, in contract order. */
    public static Map<String, JsonNode> tools(ObjectMapper mapper) {
        Map<String, JsonNode> byName = new LinkedHashMap<>();
        for (JsonNode tool : load(mapper).path("tools")) {
            byName.put(tool.path("name").stringValue(), tool);
        }
        return byName;
    }

    private static JsonNode load(ObjectMapper mapper) {
        try (InputStream in = ToolContract.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " not found on the classpath");
            }
            return mapper.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load " + RESOURCE, e);
        }
    }
}
