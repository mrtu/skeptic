package dev.joao.skeptic.mcp.internal.schema;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.util.Optional;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/**
 * Validates JSON against JSON Schema using networknt/json-schema-validator 3.x.
 */
public final class SchemaValidator {
    private final SchemaRegistry registry;

    public SchemaValidator() {
        this.registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    }

    /**
     * Validates data against a schema.
     *
     * @param schema JSON schema
     * @param data data to validate
     * @return empty if valid, error message if invalid
     */
    public Optional<String> validate(JsonNode schema, JsonNode data) {
        Schema compiledSchema = registry.getSchema(schema);
        var errors = compiledSchema.validate(data);

        if (errors.isEmpty()) {
            return Optional.empty();
        }

        String message = errors.stream().map(error -> error.getMessage()).collect(Collectors.joining("; "));
        return Optional.of(message);
    }
}
