package dev.joao.skeptic.ai.stream;

import java.util.ArrayList;
import java.util.List;

/**
 * Start-up assertions over system/init and settings.
 *
 * <p>Pure function that checks the conditions in DESIGN §7.6. Each failure has a reason code.
 */
public final class StartupAssertions {
    private StartupAssertions() {}

    /**
     * Check all start-up assertions.
     *
     * @param init the system/init event
     * @param expectedSkill the skill name expected to be loaded (e.g. "code-review")
     * @param expectedMcpServer the MCP server name expected to be connected (e.g. "skeptic")
     * @param expectedMcpTools the tools the MCP server should provide (e.g. ["mcp__skeptic__plan"])
     * @param expectedModel the model name from settings
     * @param expectedPermissionMode the permission mode from settings
     * @return list of failures, empty if all pass
     */
    public static List<AssertionFailure> check(
            SystemInitEvent init,
            String expectedSkill,
            String expectedMcpServer,
            List<String> expectedMcpTools,
            String expectedModel,
            String expectedPermissionMode) {
        List<AssertionFailure> failures = new ArrayList<>();

        // Check MCP server connected
        boolean mcpConnected = init.mcpServers().stream()
                .anyMatch(s -> s.name().equals(expectedMcpServer) && "connected".equals(s.status()));
        if (!mcpConnected) {
            failures.add(new AssertionFailure(
                    "MCP_NOT_CONNECTED",
                    "MCP server '"
                            + expectedMcpServer
                            + "' not connected. Found: "
                            + describeMcpServers(init.mcpServers())));
        }

        // Check expected MCP tools are present
        for (String expectedTool : expectedMcpTools) {
            if (!init.tools().contains(expectedTool)) {
                failures.add(new AssertionFailure(
                        "MCP_TOOL_MISSING",
                        "Expected MCP tool '" + expectedTool + "' not in tools array. Found: "
                                + describeTools(init.tools(), expectedMcpServer)));
            }
        }

        // Check no unexpected MCP tools (from other servers)
        for (String tool : init.tools()) {
            if (tool.startsWith("mcp__") && !tool.startsWith("mcp__" + expectedMcpServer + "__")) {
                failures.add(new AssertionFailure(
                        "UNEXPECTED_MCP_TOOL",
                        "Unexpected MCP tool from another server: '" + tool + "'. " + "Only tools from '"
                                + expectedMcpServer + "' are expected"));
            }
        }

        // Check skill loaded
        if (!init.skills().contains(expectedSkill)) {
            failures.add(new AssertionFailure(
                    "SKILL_NOT_LOADED", "Skill '" + expectedSkill + "' not in skills array. Found: " + init.skills()));
        }

        // Check model matches
        if (!expectedModel.equals(init.model())) {
            failures.add(new AssertionFailure(
                    "MODEL_MISMATCH", "Expected model '" + expectedModel + "' but got '" + init.model() + "'"));
        }

        // Check permission mode matches
        if (!expectedPermissionMode.equals(init.permissionMode())) {
            failures.add(new AssertionFailure(
                    "PERMISSION_MODE_MISMATCH",
                    "Expected permission mode '"
                            + expectedPermissionMode
                            + "' but got '"
                            + init.permissionMode()
                            + "'"));
        }

        return failures;
    }

    private static String describeTools(List<String> tools, String expectedServer) {
        String prefix = "mcp__" + expectedServer + "__";
        List<String> serverTools =
                tools.stream().filter(t -> t.startsWith(prefix)).toList();
        return serverTools.isEmpty() ? "none from " + expectedServer : String.join(", ", serverTools);
    }

    private static String describeMcpServers(List<SystemInitEvent.McpServer> servers) {
        return servers.stream()
                .map(s -> s.name() + "(" + s.status() + ")")
                .reduce((a, b) -> a + ", " + b)
                .orElse("none");
    }

    /** An assertion failure with a reason code. */
    public record AssertionFailure(String code, String message) {}
}
