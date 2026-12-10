package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code contracts/openapi.yaml}, read from the repository (never a copy), and a validator for real responses: the
 * status must be declared for the operation, the content type must match, and the body must validate against the
 * declared schema (JSON Schema 2020-12, formats asserted).
 */
public final class OpenApiContract {

    private static final Set<String> METHODS = Set.of("get", "put", "post", "delete", "patch", "head", "options");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final OpenApiContract INSTANCE = new OpenApiContract(findContract());

    private final ObjectNode document;
    private final SchemaRegistry registry;

    private OpenApiContract(Path file) {
        try {
            Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
            Object tree = yaml.load(Files.readString(file));
            this.document = (ObjectNode) JSON.valueToTree(tree);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String text = JSON.writeValueAsString(document);
        this.registry = SchemaRegistry.withDefaultDialect(
                SpecificationVersion.DRAFT_2020_12, builder -> builder.schemas(Map.of("urn:skeptic:openapi", text)));
    }

    public static OpenApiContract get() {
        return INSTANCE;
    }

    /** The node at a JSON pointer into the contract, missing when there is none. */
    public tools.jackson.databind.JsonNode at(String pointer) {
        return document.at(pointer);
    }

    /** Every operation in the contract, as {@code "GET /api/jobs/{id}"}. */
    public Set<String> operations() {
        Set<String> operations = new TreeSet<>();
        document.get("paths")
                .properties()
                .forEach(path -> path.getValue().propertyNames().stream()
                        .filter(METHODS::contains)
                        .forEach(method -> operations.add(method.toUpperCase(Locale.ROOT) + " " + path.getKey())));
        return operations;
    }

    /**
     * Problems with a response to {@code method path}, empty when it is valid. {@code path} is the contract's
     * template, such as {@code /api/jobs/{id}}.
     */
    public List<String> problems(String method, String path, int status, @Nullable String contentType, String body) {
        List<String> problems = new ArrayList<>();
        String operation = "/paths/" + escape(path) + "/" + method.toLowerCase(Locale.ROOT);
        if (document.at(operation).isMissingNode()) {
            return List.of(method + " " + path + " is not in the contract");
        }
        String responsePointer = operation + "/responses/" + status;
        JsonNode response = document.at(responsePointer);
        if (response.isMissingNode()) {
            return List.of(method + " " + path + " does not declare status " + status + ", body " + body);
        }
        if (response.has("$ref")) {
            responsePointer = response.get("$ref").asString().substring(1);
            response = document.at(responsePointer);
        }
        if (!response.has("content")) {
            return body.isEmpty() ? List.of() : List.of("status " + status + " declares no body, got " + body);
        }
        String mediaType = contentType == null ? "" : contentType.split(";")[0].strip();
        if (!response.get("content").has(mediaType)) {
            return List.of("status " + status + " declares "
                    + response.get("content").propertyNames() + ", got content type " + contentType);
        }
        if (mediaType.equals("text/event-stream")) {
            return List.of();
        }
        problems.addAll(validate(responsePointer + "/content/" + escape(mediaType) + "/schema", body));
        return problems;
    }

    public void assertValid(String method, String path, int status, @Nullable String contentType, String body) {
        assertThat(problems(method, path, status, contentType, body))
                .as("%s %s %d %s", method, path, status, body)
                .isEmpty();
    }

    /** Problems with a JSON value against the schema at a JSON pointer in the contract. */
    public List<String> validate(String schemaPointer, String json) {
        assertThat(document.at(schemaPointer).isMissingNode())
                .as("schema %s exists", schemaPointer)
                .isFalse();
        String fragment = schemaPointer.replace("{", "%7B").replace("}", "%7D");
        Schema schema = registry.getSchema(SchemaLocation.of("urn:skeptic:openapi#" + fragment));
        JsonNode value;
        try {
            value = JSON.readTree(json);
        } catch (RuntimeException e) {
            return List.of("not JSON: " + json);
        }
        List<Error> errors =
                schema.validate(value, context -> context.executionConfig(c -> c.formatAssertionsEnabled(true)));
        return errors.stream().map(e -> e.toString()).toList();
    }

    /** Problems with a JSON value against {@code #/components/schemas/<name>}. */
    public List<String> validateSchema(String name, String json) {
        return validate("/components/schemas/" + name, json);
    }

    private static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }

    private static Path findContract() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("contracts/openapi.yaml");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "contracts/openapi.yaml not found above " + Path.of("").toAbsolutePath());
    }
}
