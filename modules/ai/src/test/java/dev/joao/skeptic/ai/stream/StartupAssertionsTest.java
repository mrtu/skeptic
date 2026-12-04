package dev.joao.skeptic.ai.stream;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Test start-up assertions. */
class StartupAssertionsTest {

    @Test
    void allPass() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read", "Skill", "mcp__skeptic__plan", "mcp__skeptic__unit"),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "connected", "user")),
                "claude-opus-5-5",
                "dontAsk");

        List<StartupAssertions.AssertionFailure> failures = StartupAssertions.check(
                init,
                "code-review",
                "skeptic",
                List.of("mcp__skeptic__plan", "mcp__skeptic__unit"),
                "claude-opus-5-5",
                "dontAsk");

        assertTrue(failures.isEmpty(), "All assertions should pass");
    }

    @Test
    void mcpNotConnected() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read"),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "failed", "user")),
                "claude-opus-5-5",
                "dontAsk");

        List<StartupAssertions.AssertionFailure> failures =
                StartupAssertions.check(init, "code-review", "skeptic", List.of(), "claude-opus-5-5", "dontAsk");

        assertTrue(failures.stream().anyMatch(f -> "MCP_NOT_CONNECTED".equals(f.code())), "Should have MCP failure");
    }

    @Test
    void mcpToolMissing() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read", "mcp__skeptic__plan"),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "connected", "user")),
                "claude-opus-5-5",
                "dontAsk");

        List<StartupAssertions.AssertionFailure> failures = StartupAssertions.check(
                init,
                "code-review",
                "skeptic",
                List.of("mcp__skeptic__plan", "mcp__skeptic__unit"),
                "claude-opus-5-5",
                "dontAsk");

        assertTrue(failures.stream().anyMatch(f -> "MCP_TOOL_MISSING".equals(f.code())), "Should have missing tool");
    }

    @Test
    void unexpectedMcpTool() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read", "mcp__skeptic__plan", "mcp__other__tool"),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "connected", "user")),
                "claude-opus-5-5",
                "dontAsk");

        List<StartupAssertions.AssertionFailure> failures = StartupAssertions.check(
                init, "code-review", "skeptic", List.of("mcp__skeptic__plan"), "claude-opus-5-5", "dontAsk");

        assertTrue(
                failures.stream().anyMatch(f -> "UNEXPECTED_MCP_TOOL".equals(f.code())), "Should have unexpected tool");
    }

    @Test
    void skillNotLoaded() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read"),
                List.of(),
                List.of(new SystemInitEvent.McpServer("skeptic", "connected", "user")),
                "claude-opus-5-5",
                "dontAsk");

        List<StartupAssertions.AssertionFailure> failures =
                StartupAssertions.check(init, "code-review", "skeptic", List.of(), "claude-opus-5-5", "dontAsk");

        assertTrue(failures.stream().anyMatch(f -> "SKILL_NOT_LOADED".equals(f.code())), "Should have skill failure");
    }

    @Test
    void modelMismatch() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read"),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "connected", "user")),
                "claude-haiku-5-5",
                "dontAsk");

        List<StartupAssertions.AssertionFailure> failures =
                StartupAssertions.check(init, "code-review", "skeptic", List.of(), "claude-opus-5-5", "dontAsk");

        assertTrue(failures.stream().anyMatch(f -> "MODEL_MISMATCH".equals(f.code())), "Should have model mismatch");
    }

    @Test
    void permissionModeMismatch() {
        SystemInitEvent init = createInit(
                List.of("Bash", "Read"),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "connected", "user")),
                "claude-opus-5-5",
                "ask");

        List<StartupAssertions.AssertionFailure> failures =
                StartupAssertions.check(init, "code-review", "skeptic", List.of(), "claude-opus-5-5", "dontAsk");

        assertTrue(
                failures.stream().anyMatch(f -> "PERMISSION_MODE_MISMATCH".equals(f.code())),
                "Should have permission mode mismatch");
    }

    private SystemInitEvent createInit(
            List<String> tools,
            List<String> skills,
            List<SystemInitEvent.McpServer> mcpServers,
            String model,
            String permissionMode) {
        return new SystemInitEvent(0, 0, null, "test-session", tools, skills, mcpServers, model, permissionMode);
    }
}
