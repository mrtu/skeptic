package dev.joao.skeptic.ai.stream;

import java.util.List;
import tools.jackson.databind.JsonNode;

/** user message event with tool_result blocks. */
public record UserMessageEvent(long offset, int length, JsonNode rawJson, List<ToolResultBlock> content)
        implements StreamEvent {

    /**
     * One {@code tool_result}.
     *
     * @param content a string content as it is, or the text blocks of an array content joined with newlines.
     *     Other blocks are only in {@code rawJson}
     */
    public record ToolResultBlock(String type, String toolUseId, String content, boolean isError, JsonNode rawJson) {}
}
