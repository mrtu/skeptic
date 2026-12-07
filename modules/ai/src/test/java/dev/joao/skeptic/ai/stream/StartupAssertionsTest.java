package dev.joao.skeptic.ai.stream;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.stream.StartupAssertions.AssertionFailure;
import dev.joao.skeptic.ai.stream.StartupAssertions.Expected;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.MissingNode;

/** Start-up assertions: each condition of DESIGN §7.6 fails with its own code, and only that code. */
class StartupAssertionsTest {
    private static final List<String> BUILTINS = List.of("Bash", "Read", "Grep", "Glob", "Edit", "Write", "Skill");
    private static final List<String> MCP = List.of("mcp__skeptic__plan", "mcp__skeptic__unit");
    private static final SystemInitEvent.McpServer SKEPTIC =
            new SystemInitEvent.McpServer("skeptic", "connected", "dynamic");

    private static Expected expected(boolean exact) {
        return new Expected(
                Optional.of("code-review"),
                "skeptic",
                Optional.of(Set.copyOf(MCP)),
                exact,
                Set.copyOf(BUILTINS),
                "claude-opus-5-5",
                "dontAsk");
    }

    private static List<String> tools(List<String> extra) {
        List<String> all = new ArrayList<>(BUILTINS);
        all.addAll(MCP);
        all.addAll(extra);
        return all;
    }

    private static SystemInitEvent init(
            List<String> tools,
            List<String> skills,
            List<SystemInitEvent.McpServer> servers,
            String model,
            String mode) {
        return new SystemInitEvent(
                0, 0, MissingNode.getInstance(), "test-session", tools, skills, servers, model, mode);
    }

    private static SystemInitEvent good(List<String> tools) {
        return init(tools, List.of("code-review"), List.of(SKEPTIC), "claude-opus-5-5", "dontAsk");
    }

    private static List<String> codes(SystemInitEvent init, Expected expected) {
        return StartupAssertions.check(init, expected).stream()
                .map(AssertionFailure::code)
                .toList();
    }

    @Test
    void allPass() {
        assertThat(codes(good(tools(List.of())), expected(true))).isEmpty();
        assertThat(codes(good(tools(List.of())), expected(false))).isEmpty();
    }

    @Test
    void mcpNotConnected() {
        SystemInitEvent init = init(
                tools(List.of()),
                List.of("code-review"),
                List.of(new SystemInitEvent.McpServer("skeptic", "failed", "dynamic")),
                "claude-opus-5-5",
                "dontAsk");
        assertThat(codes(init, expected(true))).containsExactly("MCP_NOT_CONNECTED");
    }

    @Test
    void mcpToolMissing() {
        List<String> tools = new ArrayList<>(tools(List.of()));
        tools.remove("mcp__skeptic__unit");
        assertThat(codes(good(tools), expected(true))).containsExactly("MCP_TOOL_MISSING");
    }

    @Test
    void anotherServersToolFailsEvenWhenTheSetIsNotExact() {
        assertThat(codes(good(tools(List.of("mcp__other__tool"))), expected(false)))
                .containsExactly("UNEXPECTED_MCP_TOOL");
    }

    @Test
    void anExtraSkepticToolFailsOnlyWhenTheSetIsExact() {
        SystemInitEvent init = good(tools(List.of("mcp__skeptic__new_write_tool")));
        assertThat(codes(init, expected(true))).containsExactly("UNEXPECTED_MCP_TOOL");
        assertThat(codes(init, expected(false))).isEmpty();
    }

    @Test
    void anyOtherMcpServerFailsWhateverItsStatus() {
        for (String status : List.of("connected", "failed", "pending")) {
            SystemInitEvent init = init(
                    tools(List.of()),
                    List.of("code-review"),
                    List.of(SKEPTIC, new SystemInitEvent.McpServer("github", status, "user")),
                    "claude-opus-5-5",
                    "dontAsk");
            assertThat(codes(init, expected(false))).as(status).containsExactly("UNEXPECTED_MCP_SERVER");
        }
    }

    @Test
    void anotherServerFailsEvenWhenTheRunNeedsNoMcp() {
        Expected none = new Expected(
                Optional.empty(), "skeptic", Optional.empty(), false, Set.copyOf(BUILTINS), "m", "dontAsk");
        SystemInitEvent withSkepticFailed = init(
                BUILTINS,
                List.of(),
                List.of(new SystemInitEvent.McpServer("skeptic", "failed", "dynamic")),
                "m",
                "dontAsk");
        assertThat(codes(withSkepticFailed, none)).isEmpty();
        SystemInitEvent withOther = init(
                BUILTINS,
                List.of(),
                List.of(new SystemInitEvent.McpServer("linear", "connected", "user")),
                "m",
                "dontAsk");
        assertThat(codes(withOther, none)).containsExactly("UNEXPECTED_MCP_SERVER");
    }

    @Test
    void aBuiltinToolNotAskedForFails() {
        // --tools dropped or changed by a CLI update: WebFetch, WebSearch or Task appear
        for (String extra : List.of("WebFetch", "WebSearch", "Task")) {
            assertThat(codes(good(tools(List.of(extra))), expected(false)))
                    .as(extra)
                    .containsExactly("UNEXPECTED_TOOL");
        }
    }

    @Test
    void aMissingBuiltinToolFails() {
        List<String> tools = new ArrayList<>(tools(List.of()));
        tools.remove("Edit");
        assertThat(codes(good(tools), expected(false))).containsExactly("TOOL_MISSING");
    }

    @Test
    void skillNotLoaded() {
        SystemInitEvent init = init(tools(List.of()), List.of("other"), List.of(SKEPTIC), "claude-opus-5-5", "dontAsk");
        assertThat(codes(init, expected(true))).containsExactly("SKILL_NOT_LOADED");
    }

    @Test
    void modelMismatch() {
        SystemInitEvent init =
                init(tools(List.of()), List.of("code-review"), List.of(SKEPTIC), "claude-haiku-5-5", "dontAsk");
        assertThat(codes(init, expected(true))).containsExactly("MODEL_MISMATCH");
    }

    @Test
    void permissionModeMismatch() {
        SystemInitEvent init =
                init(tools(List.of()), List.of("code-review"), List.of(SKEPTIC), "claude-opus-5-5", "ask");
        assertThat(codes(init, expected(true))).containsExactly("PERMISSION_MODE_MISMATCH");
    }
}
