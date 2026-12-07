package dev.joao.skeptic.ai.stream;

import java.util.List;
import tools.jackson.databind.JsonNode;

/** assistant message event with content blocks (text, tool_use). */
public record AssistantMessageEvent(
        long offset, int length, JsonNode rawJson, String messageId, List<ContentBlock> content)
        implements StreamEvent {

    public sealed interface ContentBlock {
        String type();

        JsonNode rawJson();
    }

    public record TextBlock(String type, String text, JsonNode rawJson) implements ContentBlock {}

    public record ToolUseBlock(String type, String id, String name, JsonNode input, JsonNode rawJson)
            implements ContentBlock {}

    /** A block of any other type, such as {@code thinking}, kept as raw JSON so none is dropped. */
    public record OtherBlock(String type, JsonNode rawJson) implements ContentBlock {}
}
