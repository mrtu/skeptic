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

/**
 * An ask's start-up assertions (THR §2.2): built-in tools exactly {@code Read}, {@code Grep} and {@code Glob}, MCP
 * tools exactly the ask set, no skill required, the model and permission mode of the request.
 */
class AskStartupAssertionsTest {
    private static final List<String> ASK_MCP =
            List.of("mcp__skeptic__source", "mcp__skeptic__thread_reply", "mcp__skeptic__propose_severity");
    private static final SystemInitEvent.McpServer SKEPTIC =
            new SystemInitEvent.McpServer("skeptic", "connected", "dynamic");
    private static final Expected ASK = Expected.ask(Set.copyOf(ASK_MCP), "claude-opus-5-5", "dontAsk");

    private static SystemInitEvent init(
            List<String> builtins, List<String> mcp, List<String> skills, List<SystemInitEvent.McpServer> servers) {
        List<String> tools = new ArrayList<>(builtins);
        tools.addAll(mcp);
        return new SystemInitEvent(
                0, 0, MissingNode.getInstance(), "ask-session", tools, skills, servers, "claude-opus-5-5", "dontAsk");
    }

    private static List<String> codes(SystemInitEvent init) {
        return StartupAssertions.check(init, ASK).stream()
                .map(AssertionFailure::code)
                .toList();
    }

    private static final List<String> READ_ONLY = List.of("Read", "Grep", "Glob");

    @Test
    void theAsksOwnSurfacePasses() {
        assertThat(codes(init(READ_ONLY, ASK_MCP, List.of(), List.of(SKEPTIC)))).isEmpty();
    }

    @Test
    void noSkillIsRequiredButNoneIsRefusedEither() {
        assertThat(ASK.skill()).isEmpty();
        assertThat(codes(init(READ_ONLY, ASK_MCP, List.of("code-review"), List.of(SKEPTIC))))
                .isEmpty();
    }

    @Test
    void bashFailsTheToolAssertion() {
        assertThat(codes(init(List.of("Bash", "Read", "Grep", "Glob"), ASK_MCP, List.of(), List.of(SKEPTIC))))
                .containsExactly("UNEXPECTED_TOOL");
    }

    @Test
    void editWriteOrSkillFailTheToolAssertion() {
        for (String tool : List.of("Edit", "Write", "Skill", "NotebookEdit", "WebFetch")) {
            List<String> builtins = new ArrayList<>(READ_ONLY);
            builtins.add(tool);
            assertThat(codes(init(builtins, ASK_MCP, List.of(), List.of(SKEPTIC))))
                    .as(tool)
                    .containsExactly("UNEXPECTED_TOOL");
        }
    }

    @Test
    void aMissingReadToolFails() {
        assertThat(codes(init(List.of("Read", "Grep"), ASK_MCP, List.of(), List.of(SKEPTIC))))
                .containsExactly("TOOL_MISSING");
    }

    @Test
    void aSubmissionToolOnTheServerFails() {
        List<String> mcp = new ArrayList<>(ASK_MCP);
        mcp.add("mcp__skeptic__submit_finding");

        assertThat(codes(init(READ_ONLY, mcp, List.of(), List.of(SKEPTIC)))).containsExactly("UNEXPECTED_MCP_TOOL");
    }

    @Test
    void aMissingAskToolFails() {
        assertThat(codes(init(READ_ONLY, ASK_MCP.subList(0, 2), List.of(), List.of(SKEPTIC))))
                .containsExactly("MCP_TOOL_MISSING");
    }

    @Test
    void aServerThatIsNotConnectedFails() {
        assertThat(codes(init(
                        READ_ONLY,
                        List.of(),
                        List.of(),
                        List.of(new SystemInitEvent.McpServer("skeptic", "failed", "dynamic")))))
                .contains("MCP_NOT_CONNECTED");
    }

    @Test
    void anotherServerFails() {
        List<SystemInitEvent.McpServer> servers =
                List.of(SKEPTIC, new SystemInitEvent.McpServer("github", "connected", "user"));
        List<String> mcp = new ArrayList<>(ASK_MCP);
        mcp.add("mcp__github__create_issue");

        assertThat(codes(init(READ_ONLY, mcp, List.of(), servers)))
                .containsExactlyInAnyOrder("UNEXPECTED_MCP_SERVER", "UNEXPECTED_MCP_TOOL");
    }

    @Test
    void theModelAndPermissionModeAreChecked() {
        SystemInitEvent other = new SystemInitEvent(
                0,
                0,
                MissingNode.getInstance(),
                "ask-session",
                new ArrayList<>(List.of(
                        "Read",
                        "Grep",
                        "Glob",
                        "mcp__skeptic__source",
                        "mcp__skeptic__thread_reply",
                        "mcp__skeptic__propose_severity")),
                List.of(),
                List.of(SKEPTIC),
                "claude-haiku-4-5",
                "bypassPermissions");

        assertThat(StartupAssertions.check(other, ASK).stream().map(AssertionFailure::code))
                .containsExactlyInAnyOrder("MODEL_MISMATCH", "PERMISSION_MODE_MISMATCH");
    }

    @Test
    void theAskExpectationIsExactWithTheAskBuiltins() {
        assertThat(ASK.exactMcpTools()).isTrue();
        assertThat(ASK.builtinTools()).containsExactlyInAnyOrder("Read", "Grep", "Glob");
        assertThat(ASK.mcpServer()).isEqualTo("skeptic");
        assertThat(ASK.mcpTools()).isEqualTo(Optional.of(Set.copyOf(ASK_MCP)));
    }
}
