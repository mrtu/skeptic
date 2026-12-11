package dev.joao.skeptic.ai.runner;

import java.util.List;
import java.util.Optional;

/**
 * What the start-up assertions of DESIGN §7.6 expect from a run. The model comes from the request, the permission
 * mode is always {@code dontAsk}, and the built-in tools must be exactly {@link Invocations#TOOLS}. No MCP server
 * other than {@code skeptic} may appear, whatever these expectations say.
 *
 * @param skill the skill that must be loaded and expanded from the run's copy ({@code code-review}). Empty
 *     for runs that don't call a skill, such as the pre-flight canary
 * @param skillVersion when present, the expanded skill text must contain {@code Skill version: <v>}
 * @param mcp the MCP server that must be connected, with its tools. Empty when the run doesn't need it
 */
public record StartupExpectations(Optional<String> skill, Optional<String> skillVersion, Optional<Mcp> mcp) {

    /** The server every run may use, and the only one. */
    public static final String MCP_SERVER = "skeptic";

    /**
     * The MCP server name and the tools it must list in {@code system/init}, e.g. {@code mcp__skeptic__plan}.
     *
     * @param exact true when {@code tools} is the server's whole tool set: any other {@code mcp__skeptic__*} tool
     *     then fails the run with {@code UNEXPECTED_MCP_TOOL}. False when {@code tools} are only the ones the run
     *     needs
     */
    public record Mcp(String server, List<String> tools, boolean exact) {
        public Mcp {
            tools = List.copyOf(tools);
        }
    }

    /**
     * A {@code /code-review} run: the skill copy must load, and the {@code skeptic} server must connect and list at
     * least {@code mcpTools}. Prefer {@link #reviewExact} with the server's whole tool set.
     */
    public static StartupExpectations review(Optional<String> skillVersion, List<String> mcpTools) {
        return new StartupExpectations(
                Optional.of(Invocations.SKILL), skillVersion, Optional.of(new Mcp(MCP_SERVER, mcpTools, false)));
    }

    /**
     * A {@code /code-review} run whose {@code skeptic} server must list exactly {@code mcpTools}: a missing tool or
     * an extra one aborts the run (security review of AI-3, A3).
     */
    public static StartupExpectations reviewExact(Optional<String> skillVersion, List<String> mcpTools) {
        return new StartupExpectations(
                Optional.of(Invocations.SKILL), skillVersion, Optional.of(new Mcp(MCP_SERVER, mcpTools, true)));
    }

    /**
     * An ask (THR §2.2): no skill, and the {@code skeptic} server connected with exactly {@code mcpTools}, the ask's
     * tool set as {@code mcp__skeptic__<name>}. The built-in tools are checked against {@link Invocations#ASK_TOOLS}.
     */
    public static StartupExpectations ask(List<String> mcpTools) {
        return new StartupExpectations(
                Optional.empty(), Optional.empty(), Optional.of(new Mcp(MCP_SERVER, mcpTools, true)));
    }

    /**
     * An explanation (AI-9): as an ask, no skill and the {@code skeptic} server connected with exactly {@code
     * mcpTools}, the explanation's tool set as {@code mcp__skeptic__<name>}. The built-in tools are checked against
     * {@link Invocations#ASK_TOOLS}, the read-only context run's.
     */
    public static StartupExpectations explain(List<String> mcpTools) {
        return ask(mcpTools);
    }

    /** Only the model, permission mode and tool surface are checked. */
    public static StartupExpectations none() {
        return new StartupExpectations(Optional.empty(), Optional.empty(), Optional.empty());
    }
}
