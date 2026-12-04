package dev.joao.skeptic.ai.stream;

import tools.jackson.databind.JsonNode;

/** An event type we don't recognize. Kept as raw JSON. */
public record UnknownEvent(long offset, int length, JsonNode rawJson, String type, java.util.Optional<String> subtype)
        implements StreamEvent {}
