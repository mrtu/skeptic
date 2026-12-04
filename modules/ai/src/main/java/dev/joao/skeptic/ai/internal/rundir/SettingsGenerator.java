package dev.joao.skeptic.ai.internal.rundir;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import tools.jackson.databind.ObjectMapper;

/** Generates and validates settings.json from the template. */
final class SettingsGenerator {
    private final String template;
    private final Schema schema;
    private final ObjectMapper objectMapper;

    SettingsGenerator(InputStream templateStream, InputStream schemaStream) throws IOException {
        this.template = new String(templateStream.readAllBytes(), StandardCharsets.UTF_8);
        this.objectMapper = new ObjectMapper();

        // Load schema using json-schema-validator 3.x API
        var schemaNode = objectMapper.readTree(schemaStream);
        var registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        this.schema = registry.getSchema(schemaNode);
    }

    SettingsResult generate(Path runRoot, Path outputPath) throws IOException {
        // Replace placeholders
        var settings = template.replace("{{RUN}}", runRoot.toString());

        // Validate against schema
        var settingsNode = objectMapper.readTree(settings);
        var errors = schema.validate(settingsNode);

        if (!errors.isEmpty()) {
            var reasons = new ArrayList<String>();
            for (var error : errors) {
                reasons.add(error.getMessage());
            }
            return new SettingsResult.Invalid(reasons);
        }

        // Write to file
        Files.writeString(outputPath, settings, StandardCharsets.UTF_8);
        return new SettingsResult.Valid();
    }
}
