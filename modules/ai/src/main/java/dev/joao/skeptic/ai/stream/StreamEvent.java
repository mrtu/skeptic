package dev.joao.skeptic.ai.stream;

import tools.jackson.databind.JsonNode;

/**
 * Base for all stream-json events, carrying byte offset and length.
 *
 * <p>Offset is the byte position where this event starts in the stream. Length is the UTF-8 byte
 * count of the JSON line including the newline.
 */
public sealed interface StreamEvent
        permits SystemInitEvent, AssistantMessageEvent, UserMessageEvent, ResultEvent, UnknownEvent, ParseProblemEvent {
    long offset();

    int length();

    /** Raw JSON for unknown fields. Null for parse problems. */
    JsonNode rawJson();
}
