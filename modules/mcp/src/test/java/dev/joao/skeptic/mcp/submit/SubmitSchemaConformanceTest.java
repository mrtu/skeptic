package dev.joao.skeptic.mcp.submit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The submission and proposal tools against {@code contracts/mcp-tools.json}: registered schemas equal the
 * contract, every output validates against the output schema, and every {@code validation} rule holds.
 */
final class SubmitSchemaConformanceTest {
    private final SubmitFixture f = new SubmitFixture();
    private final ToolRegistry registry = f.registry(true);
    private final SchemaValidator validator = new SchemaValidator();
    private final JsonNode contract = loadContract();

    private static final Set<String> ALL = new HashSet<>();

    static {
        ALL.addAll(SubmitTools.SUBMIT_TOOLS);
        ALL.addAll(SubmitTools.OVERLAY_TOOLS);
    }

    @Test
    void theToolSetsMatchTheContractKinds() {
        Set<String> submit = new HashSet<>();
        Set<String> propose = new HashSet<>();
        for (JsonNode tool : contract.path("tools")) {
            switch (tool.path("kind").asString()) {
                case "submit" -> submit.add(tool.path("name").asString());
                case "propose" -> propose.add(tool.path("name").asString());
                default -> {}
            }
        }
        assertThat(SubmitTools.SUBMIT_TOOLS).isEqualTo(submit);
        assertThat(SubmitTools.OVERLAY_TOOLS).isEqualTo(propose);
    }

    @Test
    void registeredSchemasEqualTheContract() {
        assertThat(registry.listTools()).isEqualTo(ALL);
        for (String name : ALL) {
            JsonNode tool = tool(name);
            assertThat(registry.getInputSchema(name)).as(name).contains(tool.get("inputSchema"));
            assertThat(registry.getOutputSchema(name)).as(name).contains(tool.get("outputSchema"));
        }
    }

    @Test
    void acceptedAndRejectedOutputsValidateAgainstTheOutputSchema() {
        Map<String, ObjectNode> valid = samples();
        for (String name : ALL) {
            ToolResult ok = registry.call(f.scope, name, valid.get(name));
            JsonNode okOut = SubmitFixture.out(ok);
            assertThat(okOut.path("status").asString()).as(name).isIn("accepted", "queued");
            assertValid(name, okOut);

            ToolResult bad = registry.call(f.scope, name, broken(name, valid.get(name)));
            JsonNode badOut = SubmitFixture.out(bad);
            assertThat(badOut.path("status").asString()).as(name).isEqualTo("rejected");
            assertThat(badOut.path(name.startsWith("submit_") ? "errors" : "reasons"))
                    .as(name)
                    .isNotEmpty();
            assertValid(name, badOut);
        }
    }

    /** A sample that the schema and validation block accept but a handler or sink rejects. */
    private ObjectNode broken(String name, ObjectNode valid) {
        ObjectNode args = valid.deepCopy();
        return switch (name) {
            case "submit_finding" -> args.put("id", "1-W1");
            case "submit_disposition" -> args.put("id", "101-N7");
            case "submit_hint" -> args.put("text", " ");
            default -> args.put("module", "unknown");
        };
    }

    private void assertValid(String name, JsonNode out) {
        assertThat(validator.validate(tool(name).get("outputSchema"), out))
                .as(name + " output " + out)
                .isEmpty();
    }

    @Test
    void everyValidationRuleOfEveryToolIsEnforced() {
        Map<String, ObjectNode> valid = samples();
        int checked = 0;
        for (String name : ALL) {
            JsonNode rules = tool(name).path("inputSchema").path("validation");
            for (String key : rules.propertyNames()) {
                for (String rule : rules.get(key).propertyNames()) {
                    ObjectNode args = valid.get(name).deepCopy();
                    violate(args, key, rule, rules.get(key).get(rule));
                    ToolResult r = registry.call(f.scope, name, args);
                    assertThat(r.error())
                            .as(name + " " + key + " " + rule + " with " + args)
                            .hasValueSatisfying(e -> {
                                assertThat(e.code()).isEqualTo("validation_error");
                                assertThat(e.details())
                                        .hasValueSatisfying(d -> assertThat(d).contains(key));
                            });
                    checked++;
                }
            }
        }
        assertThat(checked).as("rules checked").isGreaterThanOrEqualTo(30);
        assertThat(f.submissions.calls).isEmpty();
        assertThat(f.proposals.calls).isEmpty();
    }

    @Test
    void validSamplesPassTheValidationBlocks() {
        samples()
                .forEach((name, args) -> assertThat(
                                registry.call(f.scope, name, args).error())
                        .as(name)
                        .isEmpty());
    }

    @Test
    void unknownPropertiesAndMissingRequiredFieldsAreSchemaErrors() {
        ObjectNode extra = f.finding().put("pr", 999);
        assertThat(registry.call(f.scope, "submit_finding", extra).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
        ObjectNode missing = f.finding();
        missing.remove("anchors");
        assertThat(registry.call(f.scope, "submit_finding", missing).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
        ObjectNode anchorExtra = f.finding();
        ((ObjectNode) SubmitFixture.array(anchorExtra, "anchors").get(0)).put("commit", "abc");
        assertThat(registry.call(f.scope, "submit_finding", anchorExtra).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_input"));
        assertThat(f.submissions.calls).isEmpty();
    }

    /** Breaks one rule at a path such as {@code anchors[].side} or {@code anchor.start}. */
    private void violate(ObjectNode args, String key, String rule, JsonNode limit) {
        String[] segments = key.split("\\.");
        ObjectNode target = args;
        for (int i = 0; i < segments.length - 1; i++) {
            String seg = segments[i];
            JsonNode child = seg.endsWith("[]")
                    ? target.get(seg.substring(0, seg.length() - 2)).get(0)
                    : target.get(seg);
            assertThat(child).as("sample has " + key).isInstanceOf(ObjectNode.class);
            target = (ObjectNode) child;
        }
        String field = segments[segments.length - 1];
        if (field.endsWith("[]") && rule.equals("maxLength")) {
            // A rule on each item of an array of strings, such as files[]
            ((ArrayNode) target.get(field.substring(0, field.length() - 2))).set(0, "x".repeat(limit.asInt() + 1));
            return;
        }
        switch (rule) {
            case "allowedValues" -> target.put(field, "not-allowed");
            case "pattern" -> target.put(field, "!!");
            case "minimum" -> target.put(field, limit.asInt() - 1);
            case "minLength" -> target.put(field, "");
            case "maxLength" -> target.put(field, "x".repeat(limit.asInt() + 1));
            case "minItems" -> {
                JsonNode first = target.get(field).get(0).deepCopy();
                ArrayNode a = target.putArray(field);
                for (int i = 0; i < limit.asInt() - 1; i++) {
                    a.add(first.deepCopy());
                }
            }
            case "maxItems" -> {
                JsonNode first = target.get(field).get(0).deepCopy();
                ArrayNode a = target.putArray(field);
                for (int i = 0; i <= limit.asInt(); i++) {
                    a.add(first.deepCopy());
                }
            }
            default -> throw new AssertionError("no violation for rule " + rule);
        }
    }

    /** A valid input for every tool, using every field the validation blocks name. */
    private Map<String, ObjectNode> samples() {
        ObjectNode hint =
                f.mapper.createObjectNode().put("kind", "risk").put("text", "t").put("unit", "U1");
        hint.set("anchor", f.anchor("HEAD", "src/Svc.java", 1, 1, "class Svc {", "related"));

        ObjectNode overlayFinding = f.mapper
                .createObjectNode()
                .put("module", "polymon")
                .put("kind", "bug")
                .put("severity", "low")
                .put("summary", "s");
        overlayFinding
                .putArray("evidence")
                .addObject()
                .put("path", "src/Svc.java")
                .put("line", 2)
                .put("side", "BASE")
                .put("note", "n");

        ObjectNode learn = f.mapper.createObjectNode().put("module", "polymon").put("question", "q");
        learn.putArray("files").add("src/Svc.java");

        ObjectNode flow = f.mapper
                .createObjectNode()
                .put("module", "polymon")
                .put("name", "n")
                .put("description", "d")
                .put("question", "q");
        flow.putObject("entry").put("id", "Api#post()").put("kind", "REST");
        ArrayNode steps = flow.putArray("steps");
        steps.addObject()
                .put("id", "Svc#run()")
                .put("edge", "call")
                .put("file", "src/Svc.java")
                .put("line", 4)
                .put("endLine", 5)
                .put("note", "a");
        steps.addObject()
                .put("id", "Svc#store()")
                .put("edge", "via")
                .put("via", "Wrap#sync()")
                .put("note", "b");

        return Map.of(
                "submit_finding", f.finding(),
                "submit_disposition",
                        f.mapper
                                .createObjectNode()
                                .put("id", "101-B1")
                                .put("disposition", "fixed")
                                .put("rationale", "r"),
                "submit_hint", hint,
                "overlay_finding", overlayFinding,
                "overlay_learn", learn,
                "overlay_flow", flow,
                "overlay_flag",
                        f.mapper
                                .createObjectNode()
                                .put("module", "polymon")
                                .put("symbol", "Svc#run()")
                                .put("note", "n"));
    }

    private JsonNode tool(String name) {
        for (JsonNode tool : contract.path("tools")) {
            if (tool.path("name").asString().equals(name)) {
                return tool;
            }
        }
        throw new AssertionError("no tool " + name + " in the contract");
    }

    private JsonNode loadContract() {
        // The repository's contract, not the packaged copy, so a stale copy fails this test
        Path current = Path.of(".").toAbsolutePath().normalize();
        List<Path> tried = new ArrayList<>();
        while (current != null) {
            Path candidate = current.resolve("contracts/mcp-tools.json");
            tried.add(candidate);
            if (Files.exists(candidate)) {
                try {
                    return f.mapper.readTree(Files.readString(candidate));
                } catch (java.io.IOException e) {
                    throw new AssertionError(e);
                }
            }
            current = current.getParent();
        }
        throw new AssertionError("contracts/mcp-tools.json not found in " + tried);
    }
}
