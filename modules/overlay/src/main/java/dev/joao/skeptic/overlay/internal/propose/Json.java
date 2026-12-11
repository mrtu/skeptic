package dev.joao.skeptic.overlay.internal.propose;

import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** One JSON mapper for payloads and stored values, with tight read limits: payloads are untrusted. */
final class Json {
    /** The largest payload taken, far above any valid one. */
    static final int MAX_PAYLOAD_CHARS = 256 * 1024;

    static final ObjectMapper MAPPER = JsonMapper.builder(JsonFactory.builder()
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxNestingDepth(16)
                            .maxStringLength(MAX_PAYLOAD_CHARS)
                            .maxNumberLength(20)
                            .build())
                    .build())
            .build();

    private Json() {}

    /** The payload as an object, or empty when it is too long, not JSON or not an object. */
    static Optional<JsonNode> object(String text) {
        if (text.length() > MAX_PAYLOAD_CHARS) {
            return Optional.empty();
        }
        try {
            JsonNode node = MAPPER.readTree(text);
            return node != null && node.isObject() ? Optional.of(node) : Optional.empty();
        } catch (JacksonException e) {
            return Optional.empty();
        }
    }
}
