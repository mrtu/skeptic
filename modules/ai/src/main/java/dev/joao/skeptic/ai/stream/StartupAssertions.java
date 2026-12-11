package dev.joao.skeptic.ai.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Start-up assertions over system/init and settings.
 *
 * <p>Pure function that checks the conditions in DESIGN §7.6. Each failure has a reason code. The tool surface is
 * checked as a whole (security review of AI-3, A3): the built-in tools must be exactly the expected set, no MCP
 * server other than the expected one may appear, and no MCP tool from another server may appear.
 */
public final class StartupAssertions {
    private StartupAssertions() {}

    /**
     * What a run's {@code system/init} must show.
     *
     * @param skill the skill that must be loaded, empty when the run calls none
     * @param mcpServer the only MCP server allowed in {@code mcp_servers}, for example {@code skeptic}
     * @param mcpTools when present, the server must be connected and list these tools. Empty when the run doesn't
     *     need the server: it may then be listed in any state, but still no other server may
     * @param exactMcpTools true when {@code mcpTools} is the server's whole tool set, so any other
     *     {@code mcp__<server>__*} tool fails too
     * @param builtinTools the exact set of non-MCP tools, which is what {@code --tools} asked for
     * @param model the model from the request
     * @param permissionMode the permission mode from the request
     */
    public record Expected(
            Optional<String> skill,
            String mcpServer,
            Optional<Set<String>> mcpTools,
            boolean exactMcpTools,
            Set<String> builtinTools,
            String model,
            String permissionMode) {
        public Expected {
            mcpTools = mcpTools.map(Set::copyOf);
            builtinTools = Set.copyOf(builtinTools);
        }

        /** The built-in tools of an ask (THR §2.2), and its only ones. */
        public static final Set<String> ASK_BUILTIN_TOOLS = Set.of("Read", "Grep", "Glob");

        /**
         * What an ask's {@code system/init} must show (THR §2.2): built-in tools exactly {@code Read}, {@code Grep}
         * and {@code Glob}, the {@code skeptic} server connected with exactly {@code mcpTools}, no other server, no
         * skill required, and the model and permission mode of the request. An ask checks no skill expansion.
         *
         * @param mcpTools the ask's tool set, as {@code mcp__skeptic__<name>}
         */
        public static Expected ask(Set<String> mcpTools, String model, String permissionMode) {
            return new Expected(
                    Optional.empty(), "skeptic", Optional.of(mcpTools), true, ASK_BUILTIN_TOOLS, model, permissionMode);
        }
    }

    /**
     * Check all start-up assertions.
     *
     * @return list of failures, empty if all pass
     */
    public static List<AssertionFailure> check(SystemInitEvent init, Expected expected) {
        List<AssertionFailure> failures = new ArrayList<>();
        String server = expected.mcpServer();
        String prefix = "mcp__" + server + "__";

        if (expected.mcpTools().isPresent()) {
            boolean connected =
                    init.mcpServers().stream().anyMatch(s -> s.name().equals(server) && "connected".equals(s.status()));
            if (!connected) {
                failures.add(new AssertionFailure(
                        "MCP_NOT_CONNECTED",
                        "MCP server '" + server + "' not connected. Found: " + describeMcpServers(init.mcpServers())));
            }
            for (String tool : new TreeSet<>(expected.mcpTools().get())) {
                if (!init.tools().contains(tool)) {
                    failures.add(new AssertionFailure(
                            "MCP_TOOL_MISSING",
                            "Expected MCP tool '" + tool + "' not in tools array. Found: "
                                    + describeTools(init.tools(), prefix, server)));
                }
            }
        }

        for (SystemInitEvent.McpServer listed : init.mcpServers()) {
            if (!listed.name().equals(server)) {
                failures.add(new AssertionFailure(
                        "UNEXPECTED_MCP_SERVER",
                        "Unexpected MCP server '" + listed.name() + "' (" + listed.status() + "). Only '" + server
                                + "' is allowed"));
            }
        }

        for (String tool : init.tools()) {
            if (!tool.startsWith("mcp__")) {
                continue;
            }
            if (!tool.startsWith(prefix)) {
                failures.add(new AssertionFailure(
                        "UNEXPECTED_MCP_TOOL",
                        "Unexpected MCP tool from another server: '" + tool + "'. Only tools from '" + server
                                + "' are expected"));
            } else if (expected.exactMcpTools()
                    && !expected.mcpTools().orElse(Set.of()).contains(tool)) {
                failures.add(new AssertionFailure(
                        "UNEXPECTED_MCP_TOOL",
                        "Unexpected MCP tool '" + tool + "': not in the expected set of '" + server + "'"));
            }
        }

        Set<String> builtins = new TreeSet<>();
        for (String tool : init.tools()) {
            if (!tool.startsWith("mcp__")) {
                builtins.add(tool);
            }
        }
        Set<String> extra = new TreeSet<>(builtins);
        extra.removeAll(expected.builtinTools());
        if (!extra.isEmpty()) {
            failures.add(new AssertionFailure(
                    "UNEXPECTED_TOOL",
                    "Built-in tools not asked for in --tools: " + extra + ". Expected exactly "
                            + new TreeSet<>(expected.builtinTools())));
        }
        Set<String> missing = new TreeSet<>(expected.builtinTools());
        missing.removeAll(builtins);
        if (!missing.isEmpty()) {
            failures.add(new AssertionFailure(
                    "TOOL_MISSING",
                    "Built-in tools missing from system/init: " + missing + ". Expected exactly "
                            + new TreeSet<>(expected.builtinTools())));
        }

        if (expected.skill().isPresent()
                && !init.skills().contains(expected.skill().get())) {
            failures.add(new AssertionFailure(
                    "SKILL_NOT_LOADED",
                    "Skill '" + expected.skill().get() + "' not in skills array. Found: " + init.skills()));
        }

        if (!expected.model().equals(init.model())) {
            failures.add(new AssertionFailure(
                    "MODEL_MISMATCH", "Expected model '" + expected.model() + "' but got '" + init.model() + "'"));
        }

        if (!expected.permissionMode().equals(init.permissionMode())) {
            failures.add(new AssertionFailure(
                    "PERMISSION_MODE_MISMATCH",
                    "Expected permission mode '" + expected.permissionMode() + "' but got '" + init.permissionMode()
                            + "'"));
        }

        return failures;
    }

    private static String describeTools(List<String> tools, String prefix, String server) {
        List<String> serverTools =
                tools.stream().filter(t -> t.startsWith(prefix)).toList();
        return serverTools.isEmpty() ? "none from " + server : String.join(", ", serverTools);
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
