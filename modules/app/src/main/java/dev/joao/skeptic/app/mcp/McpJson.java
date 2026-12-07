package dev.joao.skeptic.app.mcp;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON mapper of the MCP transport, kept apart from Spring's so its settings can't drift. Strict on input: a
 * duplicate key or trailing content is a parse error, so a request can't mean two things.
 */
public final class McpJson {

    private final ObjectMapper mapper = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public ObjectMapper mapper() {
        return mapper;
    }

    public byte[] write(JsonNode node) {
        return mapper.writeValueAsBytes(node);
    }

    /** The fixed answer when something outside the tools fails. Says nothing about the cause. */
    public byte[] internalError() {
        return write(mapper.createObjectNode()
                .put("jsonrpc", "2.0")
                .putNull("id")
                .set(
                        "error",
                        mapper.createObjectNode()
                                .put("code", McpProtocol.INTERNAL_ERROR)
                                .put("message", "Internal error")));
    }
}
