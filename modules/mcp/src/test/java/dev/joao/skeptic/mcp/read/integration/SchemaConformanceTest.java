package dev.joao.skeptic.mcp.read.integration;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactSource;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.schema.SchemaValidator;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tests that all MCP-1 tools conform to their schemas in contracts/mcp-tools.json.
 * Validates input schemas match contracts, sample inputs/outputs validate, and invalid inputs are rejected.
 */
class SchemaConformanceTest {
    private static final Set<String> MCP1_TOOLS = Set.of(
            "github_pr",
            "github_threads",
            "github_checks",
            "ci_log",
            "linear_issue",
            "facts",
            "source",
            "grep",
            "history");

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaValidator validator = new SchemaValidator();

    @Test
    void allMcp1ToolsAreRegistered() throws IOException {
        ToolRegistry registry = createRegistry();
        JsonNode contracts = loadContracts();
        JsonNode tools = contracts.get("tools");

        Set<String> registeredTools = new HashSet<>();

        for (JsonNode toolDef : tools) {
            String toolName = toolDef.get("name").asString();
            if (MCP1_TOOLS.contains(toolName)) {
                assertTrue(registry.listTools().contains(toolName), "Tool " + toolName + " should be registered");
                registeredTools.add(toolName);
            }
        }

        assertEquals(MCP1_TOOLS, registeredTools, "All MCP-1 tools should be registered");
    }

    @Test
    void registeredInputSchemasMatchContracts() throws IOException {
        ToolRegistry registry = createRegistry();
        JsonNode contracts = loadContracts();
        JsonNode tools = contracts.get("tools");

        for (JsonNode toolDef : tools) {
            String toolName = toolDef.get("name").asString();
            if (!MCP1_TOOLS.contains(toolName)) {
                continue;
            }

            JsonNode contractSchema = toolDef.get("inputSchema");
            JsonNode registeredSchema = registry.getInputSchema(toolName).orElse(null);

            assertNotNull(registeredSchema, "Tool " + toolName + " should have an input schema");
            assertEquals(contractSchema, registeredSchema, "Input schema for " + toolName + " should match contract");
        }
    }

    @Test
    void validSampleInputsPassValidation() throws IOException {
        ToolRegistry registry = createRegistryWithData();
        ReviewScope scope = createScopeWithData();

        // github_pr: empty args
        ToolResult prResult = registry.call(scope, "github_pr", mapper.createObjectNode());
        // May fail with not_found, but shouldn't fail with schema error
        assertFalse(prResult.error().map(e -> e.code().equals("invalid_input")).orElse(false));

        // ci_log: check required
        ObjectNode ciLogArgs = mapper.createObjectNode().put("check", "test");
        ToolResult ciLogResult = registry.call(scope, "ci_log", ciLogArgs);
        assertFalse(
                ciLogResult.error().map(e -> e.code().equals("invalid_input")).orElse(false));

        // source: path and side required
        ObjectNode sourceArgs =
                mapper.createObjectNode().put("path", "src/Foo.java").put("side", "HEAD");
        ToolResult sourceResult = registry.call(scope, "source", sourceArgs);
        assertFalse(
                sourceResult.error().map(e -> e.code().equals("invalid_input")).orElse(false));

        // grep: pattern required
        ObjectNode grepArgs = mapper.createObjectNode().put("pattern", "test");
        ToolResult grepResult = registry.call(scope, "grep", grepArgs);
        assertFalse(
                grepResult.error().map(e -> e.code().equals("invalid_input")).orElse(false));
    }

    @Test
    void invalidInputsAreRejected() throws IOException {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        // Missing required field: ci_log without check
        ToolResult result1 = registry.call(scope, "ci_log", mapper.createObjectNode());
        assertTrue(result1.error().isPresent());
        assertEquals("invalid_input", result1.error().get().code());

        // Missing required field: source without path
        ObjectNode args2 = mapper.createObjectNode().put("side", "HEAD");
        ToolResult result2 = registry.call(scope, "source", args2);
        assertTrue(result2.error().isPresent());
        assertEquals("invalid_input", result2.error().get().code());

        // Wrong type: pattern as number instead of string
        ObjectNode args3 = mapper.createObjectNode().put("pattern", 123);
        ToolResult result3 = registry.call(scope, "grep", args3);
        assertTrue(result3.error().isPresent());
        assertEquals("invalid_input", result3.error().get().code());
    }

    @Test
    void handlerOutputsValidateAgainstSchemas() throws IOException {
        ToolRegistry registry = createRegistryWithData();
        ReviewScope scope = createScopeWithData();
        JsonNode contracts = loadContracts();
        JsonNode tools = contracts.get("tools");

        // Find each MCP-1 tool and validate its output
        for (JsonNode toolDef : tools) {
            String toolName = toolDef.get("name").asString();
            if (!MCP1_TOOLS.contains(toolName)) {
                continue;
            }

            JsonNode outputSchema = toolDef.get("outputSchema");
            ObjectNode args = getSampleArgsForTool(toolName);

            ToolResult result = registry.call(scope, toolName, args);

            // If tool returned data, validate it
            if (result.isSuccess() && result.data().isPresent()) {
                JsonNode data = result.data().get();
                var validationError = validator.validate(outputSchema, data);
                assertTrue(
                        validationError.isEmpty(),
                        "Output for " + toolName + " should validate against schema. Error: "
                                + validationError.orElse(""));
            }
        }
    }

    private ToolRegistry createRegistry() {
        return ReadTools.createRegistry(
                new InMemoryPrSnapshots(),
                new InMemoryFactsStore(),
                InMemoryGit.of(new RepoSpec(List.of(), Map.of())),
                mapper);
    }

    private ToolRegistry createRegistryWithData() {
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        InMemoryFactsStore factsStore = new InMemoryFactsStore();
        InMemoryGit git = InMemoryGit.of(new RepoSpec(
                List.of(new RepoSpec.CommitSpec(
                        "head", List.of(), Map.of("src/Foo.java", "public class Foo {}\n"), Map.of())),
                Map.of()));

        // Add sample data
        CommitSha head = git.sha("head");
        PrContext ctx = new PrContext(
                PrNumber.of(1),
                "Test PR",
                "alice",
                "Description",
                "open",
                "main",
                head,
                List.of(),
                List.of(),
                List.of(new CiCheck("test", "success", List.of(), List.of())),
                List.of());
        snapshots.save(new PrSnapshot(
                PrNumber.of(1),
                "Test PR",
                "alice",
                "https://github.com/owner/repo/pull/1",
                "main",
                head,
                head,
                head,
                new MutableClock().instant(),
                ctx));

        Fact fact = new Fact("F1", FactKind.SIZE, FactSource.GIT, head, "Size fact", null);
        FactsPack pack = new FactsPack(PrNumber.of(1), head, head, new MutableClock().instant(), List.of(fact));
        factsStore.save(pack);

        return ReadTools.createRegistry(snapshots, factsStore, git, mapper);
    }

    private ReviewScope createScope() {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"),
                PrNumber.of(1),
                CommitSha.of("0000000000000000000000000000000000000001"),
                CommitSha.of("0000000000000000000000000000000000000002"),
                Set.of());
    }

    private ReviewScope createScopeWithData() {
        // Uses the commit from createRegistryWithData()
        InMemoryGit git = InMemoryGit.of(new RepoSpec(
                List.of(new RepoSpec.CommitSpec(
                        "head", List.of(), Map.of("src/Foo.java", "public class Foo {}\n"), Map.of())),
                Map.of()));
        CommitSha head = git.sha("head");
        return new ReviewScope(JobId.of("01JDTEST00000000000000000A"), PrNumber.of(1), head, head, Set.of());
    }

    private ObjectNode getSampleArgsForTool(String toolName) {
        return switch (toolName) {
            case "github_pr", "github_threads", "github_checks" -> mapper.createObjectNode();
            case "ci_log" -> mapper.createObjectNode().put("check", "test");
            case "linear_issue" -> mapper.createObjectNode().put("id", "OA-123");
            case "facts" -> mapper.createObjectNode();
            case "source" ->
                mapper.createObjectNode().put("path", "src/Foo.java").put("side", "HEAD");
            case "grep" -> mapper.createObjectNode().put("pattern", "class");
            case "history" ->
                mapper.createObjectNode().put("path", "src/Foo.java").put("side", "HEAD");
            default -> mapper.createObjectNode();
        };
    }

    private JsonNode loadContracts() throws IOException {
        // Read the contract from the repository, not the packaged copy, so a stale copy fails this test
        java.nio.file.Path current = java.nio.file.Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            java.nio.file.Path candidate = current.resolve("contracts/mcp-tools.json");
            if (java.nio.file.Files.exists(candidate)) {
                return mapper.readTree(java.nio.file.Files.readString(candidate));
            }
            current = current.getParent();
        }
        throw new AssertionError("contracts/mcp-tools.json not found");
    }
}
