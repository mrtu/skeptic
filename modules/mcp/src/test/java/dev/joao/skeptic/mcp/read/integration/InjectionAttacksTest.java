package dev.joao.skeptic.mcp.read.integration;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tests for injection attack prevention in MCP tools. */
class InjectionAttacksTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ToolRegistry createRegistry() {
        return ReadTools.createRegistry(
                new InMemoryPrSnapshots(),
                new InMemoryFactsStore(),
                InMemoryGit.of(new RepoSpec(
                        List.of(new RepoSpec.CommitSpec("head", List.of(), Map.of("file.txt", "content\n"), Map.of())),
                        Map.of())),
                mapper);
    }

    private ReviewScope createScope() {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"),
                PrNumber.of(1),
                CommitSha.of("0000000000000000000000000000000000000001"),
                CommitSha.of("0000000000000000000000000000000000000002"),
                Set.of());
    }

    @Test
    void sourceRefusesPathTraversalVariants() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        String[] maliciousPaths = {
            "../etc/passwd",
            "../../etc/shadow",
            "src/../../../etc/passwd",
            "./../etc/passwd",
            "/etc/passwd",
            "/usr/bin/ls"
        };

        for (String path : maliciousPaths) {
            ObjectNode args = mapper.createObjectNode().put("path", path).put("side", "HEAD");
            ToolResult result = registry.call(scope, "source", args);

            assertFalse(result.isSuccess(), "Should reject path: " + path);
            assertEquals("invalid_path", result.error().get().code());
        }

        // A backslash is an ordinary character (F1-1): these are single names looked up in git objects, never on the
        // file system, so they are simply not in the commit
        for (String path : new String[] {"..\\windows\\system32", "\\etc\\passwd"}) {
            ObjectNode args = mapper.createObjectNode().put("path", path).put("side", "HEAD");
            ToolResult result = registry.call(scope, "source", args);

            assertFalse(result.isSuccess(), "Should not read: " + path);
            assertEquals("not_found", result.error().get().code());
        }
    }

    @Test
    void sourceRefusesOptionInjection() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        String[] maliciousArgs = {"-rf", "--help", "-e malicious", "--exec=rm -rf /"};

        for (String path : maliciousArgs) {
            ObjectNode args = mapper.createObjectNode().put("path", path).put("side", "HEAD");
            ToolResult result = registry.call(scope, "source", args);

            assertFalse(result.isSuccess(), "Should reject option-like path: " + path);
            assertEquals("invalid_path", result.error().get().code());
        }
    }

    @Test
    void sourceRefusesNullBytes() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        ObjectNode args = mapper.createObjectNode().put("path", "file.txt\0.sh").put("side", "HEAD");
        ToolResult result = registry.call(scope, "source", args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_path", result.error().get().code());
    }

    @Test
    void grepRefusesOptionInjection() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        String[] maliciousPatterns = {"-e malicious", "--regexp=.*", "-i", "--exec=rm"};

        for (String pattern : maliciousPatterns) {
            ObjectNode args = mapper.createObjectNode().put("pattern", pattern);
            ToolResult result = registry.call(scope, "grep", args);

            assertFalse(result.isSuccess(), "Should reject option-like pattern: " + pattern);
            assertEquals("invalid_pattern", result.error().get().code());
        }
    }

    @Test
    void grepRefusesNullBytesInPattern() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        ObjectNode args = mapper.createObjectNode().put("pattern", "search\0--exec=malicious");
        ToolResult result = registry.call(scope, "grep", args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_pattern", result.error().get().code());
    }

    @Test
    void grepRefusesMaliciousGlob() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        String[] maliciousGlobs = {"../../../etc/**", "/etc/**", "-rf", "--delete-all"};

        for (String glob : maliciousGlobs) {
            ObjectNode args = mapper.createObjectNode().put("pattern", "test").put("pathGlob", glob);
            ToolResult result = registry.call(scope, "grep", args);

            assertFalse(result.isSuccess(), "Should reject malicious glob: " + glob);
            assertEquals("invalid_glob", result.error().get().code());
        }
    }

    @Test
    void historyRefusesPathTraversal() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        String[] maliciousPaths = {"../etc/passwd", "/etc/passwd", "-rf"};

        for (String path : maliciousPaths) {
            ObjectNode args = mapper.createObjectNode().put("path", path).put("side", "HEAD");
            ToolResult result = registry.call(scope, "history", args);

            assertFalse(result.isSuccess(), "Should reject path: " + path);
            assertEquals("invalid_path", result.error().get().code());
        }
    }

    @Test
    void ciLogRefusesInjectionInCheckName() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        // Check name is used to look up data, not passed to shell
        // But it should still not allow special characters that could cause issues
        ObjectNode args = mapper.createObjectNode().put("check", "test; rm -rf /");
        ToolResult result = registry.call(scope, "ci_log", args);

        // Should return not_found rather than executing anything
        // (The input is just used for lookup, not passed to shell)
        assertFalse(result.isSuccess());
        // Either invalid_input or not_found is acceptable
        assertTrue(result.error().get().code().equals("not_found")
                || result.error().get().code().equals("invalid_input"));
    }

    @Test
    void linearIssueRefusesInjectionInId() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        // Linear IDs must match pattern ^[A-Z][A-Z0-9]*-[0-9]+$
        // Anything else should be rejected by schema validation
        String[] maliciousIds = {
            "'; DROP TABLE users;--", "../../../etc/passwd", "OA-123; rm -rf /", "<script>alert('xss')</script>"
        };

        for (String id : maliciousIds) {
            ObjectNode args = mapper.createObjectNode().put("id", id);
            ToolResult result = registry.call(scope, "linear_issue", args);

            // Schema validation should catch these
            // (Or handler returns not_available, which is also fine)
            assertFalse(result.isSuccess(), "Should reject malicious ID: " + id);
        }
    }

    @Test
    void factsRefusesInjectionInKind() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        // Kind is validated against enum values
        ObjectNode args = mapper.createObjectNode().put("kind", "SIZE; DROP TABLE facts;--");
        ToolResult result = registry.call(scope, "facts", args);

        // Should return not_found (no facts with that kind) or error
        // Important: should not execute SQL injection
        assertFalse(result.isSuccess());
    }

    @Test
    void emptyPathsAreRejected() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        ObjectNode args1 = mapper.createObjectNode().put("path", "").put("side", "HEAD");
        ToolResult result1 = registry.call(scope, "source", args1);
        assertFalse(result1.isSuccess());

        ObjectNode args2 = mapper.createObjectNode().put("path", "").put("side", "HEAD");
        ToolResult result2 = registry.call(scope, "history", args2);
        assertFalse(result2.isSuccess());
    }

    @Test
    void emptyPatternIsRejected() {
        ToolRegistry registry = createRegistry();
        ReviewScope scope = createScope();

        ObjectNode args = mapper.createObjectNode().put("pattern", "");
        ToolResult result = registry.call(scope, "grep", args);

        assertFalse(result.isSuccess());
    }
}
