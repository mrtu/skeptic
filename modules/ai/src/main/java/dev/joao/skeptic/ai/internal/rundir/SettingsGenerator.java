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
import java.util.List;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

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
        return write(template, runRoot, outputPath);
    }

    /** Rules an ask adds to the review's deny list: no shell, no write, no skill, and {@code work/} named. */
    static final List<String> ASK_DENY = List.of(
            "Bash", "Edit", "Write", "NotebookEdit", "Skill", "Edit(/{{RUN}}/work/**)", "Write(/{{RUN}}/work/**)");

    /**
     * The settings of an ask (THR §2.2), derived from the review's template so the sandbox stays the one the pre-flight
     * checked, and only ever narrower: {@code allowRead} keeps {@code work/} and the system paths, dropping the clone,
     * the skill, the shims, the replay data and Skeptic's main clone. {@code work/} joins {@code denyWrite}, and the
     * deny list gains {@link #ASK_DENY}. Validated against the schema like a review's.
     */
    SettingsResult generateAsk(Path runRoot, Path outputPath) throws IOException {
        return write(askTemplate(template, objectMapper), runRoot, outputPath);
    }

    static String askTemplate(String reviewTemplate, ObjectMapper mapper) {
        ObjectNode root = (ObjectNode) mapper.readTree(reviewTemplate);
        ObjectNode filesystem = (ObjectNode) root.path("sandbox").path("filesystem");
        List<String> allowRead = new ArrayList<>();
        filesystem.path("allowRead").forEach(n -> {
            String path = n.asString();
            boolean run = path.startsWith("{{RUN}}");
            if ((run && path.equals("{{RUN}}/work")) || (!run && !path.startsWith("~/.skeptic"))) {
                allowRead.add(path);
            }
        });
        ArrayNode read = filesystem.putArray("allowRead");
        allowRead.forEach(read::add);
        ArrayNode denyWrite = (ArrayNode) filesystem.path("denyWrite");
        denyWrite.add("{{RUN}}/work");
        ObjectNode permissions = (ObjectNode) root.path("permissions");
        List<String> deny = new ArrayList<>();
        permissions.path("deny").forEach(n -> {
            // An ask has no clone: a rule about it names nothing
            if (!n.asString().contains("{{RUN}}/repo")) {
                deny.add(n.asString());
            }
        });
        deny.addAll(ASK_DENY);
        ArrayNode denyNode = permissions.putArray("deny");
        deny.forEach(denyNode::add);
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
    }

    private SettingsResult write(String template, Path runRoot, Path outputPath) throws IOException {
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
