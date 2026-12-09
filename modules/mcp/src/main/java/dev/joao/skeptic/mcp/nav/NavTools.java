package dev.joao.skeptic.mcp.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.mcp.internal.nav.CalleesHandler;
import dev.joao.skeptic.mcp.internal.nav.CallersHandler;
import dev.joao.skeptic.mcp.internal.nav.CompileErrorsHandler;
import dev.joao.skeptic.mcp.internal.nav.DefinitionHandler;
import dev.joao.skeptic.mcp.internal.nav.GraphDiffHandler;
import dev.joao.skeptic.mcp.internal.nav.NotYetHandler;
import dev.joao.skeptic.mcp.internal.nav.OverridesHandler;
import dev.joao.skeptic.mcp.internal.nav.PathsHandler;
import dev.joao.skeptic.mcp.internal.nav.SymbolHandler;
import dev.joao.skeptic.mcp.internal.nav.TestsForHandler;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Registers the code-navigation tools of DESIGN §8.1 into a {@link ToolRegistry}, with the schemas of
 * {@code contracts/mcp-tools.json}.
 *
 * <p>Every tool reads the review's pinned commits only: {@code side} picks the scope's merge-base ({@code BASE}) or
 * head ({@code HEAD}, the default), and the diff tools compare exactly those two. A commit whose index is missing,
 * still running or failed is an error that says so ({@code not_indexed}, {@code indexing}, {@code index_failed}),
 * never an empty list. A list cut at a limit has {@code truncated: true} and a {@code note}.
 */
public final class NavTools {
    /** The navigation tools, always registered. */
    public static final Set<String> NAV_TOOLS = Set.of(
            "symbol",
            "definition",
            "callers",
            "callees",
            "overrides",
            "paths_to_entry_points",
            "call_graph_diff",
            "compile_errors",
            "tests_for");

    /** Tools whose data comes in M4 (ANA-2, OVL-1): registered only when asked, answering {@code not_available}. */
    public static final Set<String> PENDING_TOOLS = Set.of("plan", "unit", "overlay");

    private NavTools() {}

    /**
     * Registers the navigation tools without compile errors (the tool answers {@code not_available}) and without
     * the pending tools.
     */
    public static void register(
            ToolRegistry registry, CodeIntel intel, CodeFacts facts, GitObjects git, ObjectMapper mapper) {
        register(registry, intel, facts, git, Optional.empty(), mapper, false);
    }

    /**
     * Registers the navigation tools.
     *
     * @param git lists test files by name for {@code tests_for} when head has no index
     * @param compileErrors the index's compile errors, read one file at a time when a path is asked for. Empty and
     *     {@code compile_errors} answers {@code not_available}
     * @param pendingTools registers {@code plan}, {@code unit} and {@code overlay} as well, answering
     *     {@code not_available} until M4. Off by default, so the agent is not offered tools that do nothing
     */
    public static void register(
            ToolRegistry registry,
            CodeIntel intel,
            CodeFacts facts,
            GitObjects git,
            Optional<? extends dev.joao.skeptic.core.code.CompileErrorSource> compileErrors,
            ObjectMapper mapper,
            boolean pendingTools) {
        Optional<dev.joao.skeptic.core.code.CompileErrorSource> errors =
                compileErrors.map(dev.joao.skeptic.core.code.CompileErrorSource.class::cast);
        for (Map.Entry<String, JsonNode> tool : ToolContract.tools(mapper).entrySet()) {
            String name = tool.getKey();
            boolean wanted = NAV_TOOLS.contains(name) || (pendingTools && PENDING_TOOLS.contains(name));
            if (!wanted) {
                continue;
            }
            ToolHandler handler = switch (name) {
                case "symbol" -> new SymbolHandler(facts, mapper);
                case "definition" -> new DefinitionHandler(intel, facts, mapper);
                case "callers" -> new CallersHandler(intel, facts, mapper);
                case "callees" -> new CalleesHandler(intel, facts, mapper);
                case "overrides" -> new OverridesHandler(intel, facts, mapper);
                case "paths_to_entry_points" -> new PathsHandler(intel, facts, mapper);
                case "call_graph_diff" -> new GraphDiffHandler(intel, facts, mapper);
                case "compile_errors" -> new CompileErrorsHandler(errors, facts, mapper);
                case "tests_for" -> new TestsForHandler(intel, facts, git, mapper);
                default -> new NotYetHandler(name);
            };
            JsonNode definition = tool.getValue();
            registry.register(name, definition.path("inputSchema"), definition.path("outputSchema"), handler);
        }
    }
}
