package dev.joao.skeptic.ai.stream;

import java.util.List;
import tools.jackson.databind.JsonNode;

/** user message event with tool_result blocks. */
public record UserMessageEvent(long offset, int length, JsonNode rawJson, List<ToolResultBlock> content)
        implements StreamEvent {

    public record ToolResultBlock(String type, String toolUseId, String content, boolean isError, JsonNode rawJson) {}
}
