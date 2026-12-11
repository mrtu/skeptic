package dev.joao.skeptic.mcp.internal.read;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import tools.jackson.databind.JsonNode;

/**
 * Tool registry implementation with schema validation. {@link #call} never throws: a handler failure becomes an
 * {@code internal_error} whose text says nothing of the exception, and every output, error or not, is fitted to the
 * {@link OutputBudget}.
 */
public final class ToolRegistryImpl implements ToolRegistry {
    private static final System.Logger LOG = System.getLogger(ToolRegistryImpl.class.getName());

    private final SchemaValidator validator;
    private final ConcurrentMap<String, ToolEntry> tools;
    private final OutputBudget budget;

    public ToolRegistryImpl() {
        this(OutputBudget.DEFAULT);
    }

    public ToolRegistryImpl(OutputBudget budget) {
        this.validator = new SchemaValidator();
        this.tools = new ConcurrentHashMap<>();
        this.budget = budget;
    }

    @Override
    public void register(String name, JsonNode inputSchema, JsonNode outputSchema, ToolHandler handler) {
        tools.put(name, new ToolEntry(inputSchema, outputSchema, handler));
    }

    @Override
    public Set<String> listTools() {
        return Set.copyOf(tools.keySet());
    }

    @Override
    public ToolResult call(ReviewScope scope, String toolName, JsonNode args) {
        try {
            ToolResult result = invoke(scope, toolName, args);
            return switch (result) {
                case ToolResult.Success s -> ToolResult.success(budget.fit(s.result()));
                // an error can echo the agent's input, such as a tool name or a schema failure (F3-4)
                case ToolResult.ToolError e -> budget.fit(e);
            };
        } catch (RuntimeException | StackOverflowError e) {
            // The exception text can carry paths, file content or git output: log it, never return it
            LOG.log(System.Logger.Level.WARNING, "tool " + toolName + " failed", e);
            return ToolResult.error(
                    "internal_error",
                    "The tool failed on Skeptic's side. The same call will likely fail again: try other arguments"
                            + " or another tool");
        }
    }

    private ToolResult invoke(ReviewScope scope, String toolName, JsonNode args) {
        ToolEntry entry = tools.get(toolName);
        if (entry == null) {
            return ToolResult.error("tool_not_found", "Tool not found: " + toolName);
        }

        // Validate arguments against schema
        Optional<String> validationError = validator.validate(entry.inputSchema, args);
        if (validationError.isPresent()) {
            return ToolResult.error("invalid_input", "Invalid arguments", validationError.get());
        }

        // Additional validation from the validation block (custom constraints)
        Optional<String> customValidation = validateCustomConstraints(entry.inputSchema, args);
        if (customValidation.isPresent()) {
            return ToolResult.error("validation_error", "Validation failed", customValidation.get());
        }

        // Invoke the handler
        return entry.handler.execute(scope, args);
    }

    @Override
    public Optional<JsonNode> getInputSchema(String toolName) {
        ToolEntry entry = tools.get(toolName);
        return Optional.ofNullable(entry).map(e -> e.inputSchema);
    }

    @Override
    public Optional<JsonNode> getOutputSchema(String toolName) {
        ToolEntry entry = tools.get(toolName);
        return Optional.ofNullable(entry).map(e -> e.outputSchema);
    }

    /**
     * Enforces the {@code validation} block of an input schema (contracts/mcp-tools.json), which the JSON Schema
     * validator ignores as an unknown keyword. Keys are field paths ({@code side}, {@code anchor.side},
     * {@code anchors[].side}), or {@code oneOf} naming fields of which exactly one must be present. Rules:
     * {@code allowedValues}, {@code pattern}, {@code minimum}, {@code maximum}, {@code minLength},
     * {@code maxLength}, {@code minItems}, {@code maxItems}, {@code minProperties}. An unknown rule fails closed.
     */
    public static Optional<String> validateCustomConstraints(JsonNode inputSchema, JsonNode args) {
        JsonNode validation = inputSchema.path("validation");
        for (String key : validation.propertyNames()) {
            JsonNode rules = validation.get(key);
            if (key.equals("oneOf")) {
                long present = 0;
                for (JsonNode name : rules) {
                    if (args.has(name.asString())) {
                        present++;
                    }
                }
                if (present != 1) {
                    return Optional.of("exactly one of " + rules + " is required");
                }
                continue;
            }
            for (JsonNode value : resolve(args, key)) {
                for (String rule : rules.propertyNames()) {
                    if (!satisfies(rule, rules.get(rule), value)) {
                        return Optional.of(key + " fails " + rule + " " + rules.get(rule));
                    }
                }
            }
        }
        return Optional.empty();
    }

    /** The values at a path such as {@code anchors[].side}. Missing values are skipped (required is the schema's job). */
    private static java.util.List<JsonNode> resolve(JsonNode root, String path) {
        java.util.List<JsonNode> current = java.util.List.of(root);
        for (String segment : path.split("\\.", -1)) {
            boolean each = segment.endsWith("[]");
            String name = each ? segment.substring(0, segment.length() - 2) : segment;
            java.util.List<JsonNode> next = new java.util.ArrayList<>();
            for (JsonNode node : current) {
                JsonNode child = node.path(name);
                if (child.isMissingNode() || child.isNull()) {
                    continue;
                }
                if (each) {
                    child.forEach(next::add);
                } else {
                    next.add(child);
                }
            }
            current = next;
        }
        return current;
    }

    private static boolean satisfies(String rule, JsonNode limit, JsonNode value) {
        return switch (rule) {
            case "allowedValues" -> {
                boolean found = false;
                for (JsonNode allowed : limit) {
                    found |= allowed.equals(value);
                }
                yield found;
            }
            case "pattern" ->
                value.isString()
                        && java.util.regex.Pattern.compile(limit.asString())
                                .matcher(value.asString())
                                .matches();
            case "minimum" -> value.isNumber() && value.asLong() >= limit.asLong();
            case "maximum" -> value.isNumber() && value.asLong() <= limit.asLong();
            case "minLength" ->
                value.isString()
                        && value.asString().codePointCount(0, value.asString().length()) >= limit.asInt();
            case "maxLength" ->
                value.isString()
                        && value.asString().codePointCount(0, value.asString().length()) <= limit.asInt();
            case "minItems" -> value.isArray() && value.size() >= limit.asInt();
            case "maxItems" -> value.isArray() && value.size() <= limit.asInt();
            // propose_text's fields: at least one (THR contract)
            case "minProperties" -> value.isObject() && value.size() >= limit.asInt();
            default -> false;
        };
    }

    private record ToolEntry(JsonNode inputSchema, JsonNode outputSchema, ToolHandler handler) {}
}
