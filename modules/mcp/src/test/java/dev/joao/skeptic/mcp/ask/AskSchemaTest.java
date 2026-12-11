package dev.joao.skeptic.mcp.ask;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Over {@code contracts/mcp-tools.json}: no tool an ask token is served accepts an argument that could name a
 * finding, PR, commit or job, at any depth, and every object in its input schema refuses properties it does not list.
 * The registry's schemas are the contract's.
 */
class AskSchemaTest {
    /** Argument names that would let the agent point a call elsewhere. Compared without case. */
    static final Set<String> FORBIDDEN = Set.of(
            "finding",
            "findingkey",
            "findingid",
            "key",
            "pr",
            "prnumber",
            "number",
            "pull",
            "commit",
            "sha",
            "head",
            "base",
            "ref",
            "job",
            "jobid",
            "scope",
            "message",
            "thread",
            "token");

    private final ObjectMapper mapper = new ObjectMapper();
    private final AskFixture f = new AskFixture();

    private JsonNode contractTool(String name) throws IOException {
        JsonNode contract =
                mapper.readTree(Files.readString(AskFixture.repoRoot().resolve("contracts/mcp-tools.json")));
        for (JsonNode tool : contract.path("tools")) {
            if (tool.path("name").asString().equals(name)) {
                return tool;
            }
        }
        throw new AssertionError("no tool " + name);
    }

    /** Every property name in a schema, with its path, and every object schema that allows extra properties. */
    private static void walk(String path, JsonNode schema, List<String> names, List<String> open) {
        if ("object".equals(schema.path("type").asString())) {
            if (!schema.path("additionalProperties").isBoolean()
                    || schema.path("additionalProperties").asBoolean()) {
                open.add(path);
            }
            for (String name : schema.path("properties").propertyNames()) {
                names.add(path + "." + name);
                walk(path + "." + name, schema.path("properties").path(name), names, open);
            }
        }
        if (schema.has("items")) {
            walk(path + "[]", schema.path("items"), names, open);
        }
    }

    @Test
    void noAskToolTakesAFindingPrCommitOrJobArgument() throws IOException {
        for (String tool : AskTools.TOOLS) {
            List<String> names = new ArrayList<>();
            List<String> open = new ArrayList<>();
            walk(tool, contractTool(tool).path("inputSchema"), names, open);
            for (String name : names) {
                String leaf = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                assertThat(FORBIDDEN).as(name).doesNotContain(leaf);
            }
            assertThat(open)
                    .as(tool + " objects that accept unlisted properties")
                    .isEmpty();
        }
    }

    @Test
    void theAskOnlyToolsAreKindAskInTheContract() throws IOException {
        for (String tool : AskTools.ASK_ONLY_TOOLS) {
            assertThat(contractTool(tool).path("kind").asString()).as(tool).isEqualTo("ask");
        }
        JsonNode contract =
                mapper.readTree(Files.readString(AskFixture.repoRoot().resolve("contracts/mcp-tools.json")));
        List<String> kindAsk = new ArrayList<>();
        contract.path("tools").forEach(t -> {
            if (t.path("kind").asString().equals("ask")) {
                kindAsk.add(t.path("name").asString());
            }
        });
        assertThat(kindAsk).containsExactlyInAnyOrderElementsOf(AskTools.ASK_ONLY_TOOLS);
    }

    @Test
    void theRegistryUsesTheContractsSchemas() throws IOException {
        for (String tool : AskTools.TOOLS) {
            assertThat(f.registry.getInputSchema(tool))
                    .as(tool)
                    .contains(contractTool(tool).path("inputSchema"));
            assertThat(f.registry.getOutputSchema(tool))
                    .as(tool)
                    .contains(contractTool(tool).path("outputSchema"));
        }
        assertThat(f.registry.getInputSchema("submit_finding")).isEmpty();
    }

    @Test
    void anExtraArgumentNamingAFindingIsRefusedBeforeAnyHandler() {
        for (String tool : AskTools.ASK_ONLY_TOOLS) {
            var args = f.mapper
                    .createObjectNode()
                    .put("rationale", "r")
                    .put("text", "t")
                    .put("reason", "x");
            args.put("finding", AskFixture.OTHER_FINDING.value());

            assertThat(f.call(tool, args).error().orElseThrow().code()).as(tool).isEqualTo("invalid_input");
        }
        assertThat(f.sink.reply(f.scope.job())).isEmpty();
        assertThat(f.sink.proposals(f.scope.job())).isEmpty();
    }
}
