package dev.joao.skeptic.mcp.read;

import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.internal.read.OutputBudget;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.internal.read.handlers.CiLogHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.FactsHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.GithubChecksHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.GithubPrHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.GithubThreadsHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.GrepHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.HistoryHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.LinearIssueHandler;
import dev.joao.skeptic.mcp.internal.read.handlers.SourceHandler;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Factory for creating a fully configured tool registry with all read tools (DESIGN §8.1).
 */
public final class ReadTools {
    /** Default output budget of every tool, in UTF-8 bytes of the serialised result. */
    public static final int DEFAULT_OUTPUT_BUDGET_BYTES = OutputBudget.DEFAULT_BYTES;

    /** Smallest output budget a registry accepts. */
    public static final int MIN_OUTPUT_BUDGET_BYTES = OutputBudget.MIN_BYTES;

    private ReadTools() {}

    /** A registry with all read tools and the default output budget. */
    public static ToolRegistry createRegistry(
            PrSnapshots snapshots, FactsStore factsStore, GitObjects git, ObjectMapper mapper) {
        return createRegistry(snapshots, factsStore, git, mapper, DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    /**
     * Creates a tool registry with all read tools registered. Every tool's output, including the submission tools
     * registered later, is cut to {@code outputBudgetBytes}, and lines over 2,000 characters are cut.
     *
     * @param outputBudgetBytes largest tool output in bytes, at least {@link #MIN_OUTPUT_BUDGET_BYTES}
     * @throws IllegalArgumentException when the budget is below the minimum
     */
    public static ToolRegistry createRegistry(
            PrSnapshots snapshots, FactsStore factsStore, GitObjects git, ObjectMapper mapper, int outputBudgetBytes) {
        ToolRegistry registry =
                new ToolRegistryImpl(new OutputBudget(outputBudgetBytes, OutputBudget.DEFAULT_LINE_CHARS));
        for (Map.Entry<String, JsonNode> tool : ToolContract.tools(mapper).entrySet()) {
            JsonNode toolDef = tool.getValue();
            createHandler(tool.getKey(), snapshots, factsStore, git, mapper)
                    .ifPresent(handler -> registry.register(
                            tool.getKey(), toolDef.get("inputSchema"), toolDef.get("outputSchema"), handler));
        }
        return registry;
    }

    private static Optional<ToolHandler> createHandler(
            String toolName, PrSnapshots snapshots, FactsStore factsStore, GitObjects git, ObjectMapper mapper) {
        return Optional.ofNullable(
                switch (toolName) {
                    case "github_pr" -> new GithubPrHandler(snapshots, mapper);
                    case "github_threads" -> new GithubThreadsHandler(snapshots, mapper);
                    case "github_checks" -> new GithubChecksHandler(snapshots, mapper);
                    case "ci_log" -> new CiLogHandler(snapshots, mapper);
                    case "linear_issue" -> new LinearIssueHandler(mapper);
                    case "facts" -> new FactsHandler(factsStore, mapper);
                    case "source" -> new SourceHandler(git, mapper);
                    case "grep" -> new GrepHandler(git, mapper);
                    case "history" -> new HistoryHandler(git, mapper);
                    default -> null; // Tools not owned by MCP-1
                });
    }
}
