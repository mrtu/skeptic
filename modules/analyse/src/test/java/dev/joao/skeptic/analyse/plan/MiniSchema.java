package dev.joao.skeptic.analyse.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The part of JSON Schema the contracts' output schemas use ({@code type}, {@code required}, {@code properties},
 * {@code items}, {@code additionalProperties}, {@code enum}, {@code minimum}), so analyse tests can validate against
 * {@code contracts/mcp-tools.json} without a schema library on their classpath.
 */
final class MiniSchema {
    static final Path TOOLS = Path.of("../../contracts/mcp-tools.json");
    static final JsonMapper MAPPER = JsonMapper.builder().build();

    private MiniSchema() {}

    /** The output schema of an MCP tool. */
    static JsonNode output(String tool) throws IOException {
        JsonNode tools = MAPPER.readTree(Files.readString(TOOLS)).get("tools");
        for (JsonNode t : tools) {
            if (t.get("name").asString().equals(tool)) {
                return t.get("outputSchema");
            }
        }
        throw new IllegalArgumentException("no tool " + tool);
    }

    /** Every way the value breaks the schema, empty when it validates. */
    static List<String> errors(JsonNode schema, JsonNode value) {
        List<String> errors = new ArrayList<>();
        check(schema, value, "$", errors);
        return errors;
    }

    private static void check(JsonNode schema, JsonNode value, String at, List<String> errors) {
        JsonNode type = schema.get("type");
        if (type != null && !matches(type.asString(), value)) {
            errors.add(at + ": not " + type.asString() + ": " + value);
            return;
        }
        JsonNode values = schema.get("enum");
        if (values != null) {
            boolean found = false;
            for (JsonNode v : values) {
                found |= v.equals(value);
            }
            if (!found) {
                errors.add(at + ": not one of " + values + ": " + value);
            }
        }
        JsonNode minimum = schema.get("minimum");
        if (minimum != null && value.isNumber() && value.asDouble() < minimum.asDouble()) {
            errors.add(at + ": below " + minimum + ": " + value);
        }
        if (value.isObject()) {
            JsonNode required = schema.get("required");
            if (required != null) {
                for (JsonNode r : required) {
                    if (!value.has(r.asString())) {
                        errors.add(at + ": missing " + r.asString());
                    }
                }
            }
            JsonNode properties = schema.get("properties");
            JsonNode additional = schema.get("additionalProperties");
            for (Map.Entry<String, JsonNode> field : value.properties()) {
                JsonNode property = properties == null ? null : properties.get(field.getKey());
                if (property != null) {
                    check(property, field.getValue(), at + "." + field.getKey(), errors);
                } else if (additional != null && additional.isBoolean() && !additional.asBoolean()) {
                    errors.add(at + ": unexpected " + field.getKey());
                } else if (additional != null && additional.isObject()) {
                    check(additional, field.getValue(), at + "." + field.getKey(), errors);
                }
            }
        }
        if (value.isArray() && schema.has("items")) {
            for (int i = 0; i < value.size(); i++) {
                check(schema.get("items"), value.get(i), at + "[" + i + "]", errors);
            }
        }
    }

    private static boolean matches(String type, JsonNode value) {
        return switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isString();
            case "integer" -> value.isIntegralNumber();
            case "number" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> throw new IllegalArgumentException("unsupported type " + type);
        };
    }
}
