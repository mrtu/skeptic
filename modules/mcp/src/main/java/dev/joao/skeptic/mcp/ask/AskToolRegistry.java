package dev.joao.skeptic.mcp.ask;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The tools of one ask job, bound to its {@link AskScope} when built ({@link AskTools#createRegistry}). Every call
 * reads the PR, the commits and the finding from that scope, never from its arguments. A call made with any other
 * scope is refused ({@code forbidden}) and reaches no handler, so a router that looked up the wrong registry fails
 * closed.
 *
 * <p>Like {@code ToolRegistry}, {@link #call} never throws, validates the arguments against the contract's schema
 * and {@code validation} block first, and fits every output to the output budget.
 */
public interface AskToolRegistry {
    /** The scope this registry serves. */
    AskScope scope();

    /** The tool names served, exactly {@link AskTools#TOOLS}. */
    Set<String> listTools();

    /**
     * Calls a tool for the bound scope.
     *
     * @param scope the scope the caller resolved from the bearer token. Must equal {@link #scope()}
     */
    ToolResult call(AskScope scope, String toolName, JsonNode args);

    /** The input schema of a served tool, empty for any other name. */
    Optional<JsonNode> getInputSchema(String toolName);

    /** The output schema of a served tool, empty for any other name. */
    Optional<JsonNode> getOutputSchema(String toolName);
}
