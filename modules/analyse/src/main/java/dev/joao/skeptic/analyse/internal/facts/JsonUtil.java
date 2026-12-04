package dev.joao.skeptic.analyse.internal.facts;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Serialises fact payloads to JSON with sorted map keys, so {@code facts.json} is byte-stable across runs. */
final class JsonUtil {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    private JsonUtil() {}

    static String toJson(Object payload) {
        try {
            return MAPPER.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to serialize payload", e);
        }
    }
}
