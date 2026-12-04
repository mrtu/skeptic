package dev.joao.skeptic.mcp.read;

import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * The result of a tool execution, either success with data or an error the agent can read.
 *
 * <p>Schema validation errors and path traversal rejections are tool errors, never exceptions.
 */
public sealed interface ToolResult {
    /** A successful execution with result data matching the tool's output schema. */
    record Success(JsonNode result) implements ToolResult {}

    /**
     * An error the agent can read and act on.
     *
     * @param code error code (e.g., "invalid_path", "schema_error", "not_found")
     * @param message human-readable error message
     * @param details optional additional details
     */
    record ToolError(String code, String message, Optional<String> details) implements ToolResult {
        public ToolError(String code, String message) {
            this(code, message, Optional.empty());
        }

        public ToolError(String code, String message, String details) {
            this(code, message, Optional.of(details));
        }
    }

    default boolean isSuccess() {
        return this instanceof Success;
    }

    default Optional<JsonNode> data() {
        return this instanceof Success s ? Optional.of(s.result()) : Optional.empty();
    }

    default Optional<ToolError> error() {
        return this instanceof ToolError e ? Optional.of(e) : Optional.empty();
    }

    static ToolResult success(JsonNode data) {
        return new Success(data);
    }

    static ToolResult error(String code, String message) {
        return new ToolError(code, message);
    }

    static ToolResult error(String code, String message, String details) {
        return new ToolError(code, message, details);
    }
}
