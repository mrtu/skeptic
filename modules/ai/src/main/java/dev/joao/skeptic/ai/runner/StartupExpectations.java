package dev.joao.skeptic.ai.runner;

import java.util.List;
import java.util.Optional;

/**
 * What the start-up assertions of DESIGN §7.6 expect from a run. The model comes from the request and the
 * permission mode is always {@code dontAsk}.
 *
 * @param skill the skill that must be loaded and expanded from the run's copy ({@code code-review}). Empty
 *     for runs that don't call a skill, such as the pre-flight canary
 * @param skillVersion when present, the expanded skill text must contain {@code Skill version: <v>}
 * @param mcp the MCP server that must be connected, with its tools. Empty when the run doesn't need it
 */
public record StartupExpectations(Optional<String> skill, Optional<String> skillVersion, Optional<Mcp> mcp) {

    /** The MCP server name and the tools it must list in {@code system/init}, e.g. {@code mcp__skeptic__plan}. */
    public record Mcp(String server, List<String> tools) {
        public Mcp {
            tools = List.copyOf(tools);
        }
    }

    /** A {@code /code-review} run: the skill copy must load, and the {@code skeptic} server must connect. */
    public static StartupExpectations review(Optional<String> skillVersion, List<String> mcpTools) {
        return new StartupExpectations(
                Optional.of(Invocations.SKILL), skillVersion, Optional.of(new Mcp("skeptic", mcpTools)));
    }

    /** Only the model and permission mode are checked. */
    public static StartupExpectations none() {
        return new StartupExpectations(Optional.empty(), Optional.empty(), Optional.empty());
    }
}
