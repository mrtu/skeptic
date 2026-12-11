package dev.joao.skeptic.mcp.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.IndexBusyException;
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
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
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

    /**
     * Tools whose data comes in M4 (ANA-2, OVL-1, WF-5): registered only when asked, answering from {@link PlanTools}
     * when given its sources, else {@code not_available}.
     */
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
        register(registry, intel, facts, git, compileErrors, mapper, pendingTools, Optional.empty());
    }

    /**
     * Registers the navigation tools, and the plan, unit and overlay tools over the stored plan and the
     * overlay ({@link PlanTools}).
     *
     * @param plans what the plan, unit and overlay tools read
     */
    public static void register(
            ToolRegistry registry,
            CodeIntel intel,
            CodeFacts facts,
            GitObjects git,
            Optional<? extends dev.joao.skeptic.core.code.CompileErrorSource> compileErrors,
            ObjectMapper mapper,
            PlanTools.Sources plans) {
        register(registry, intel, facts, git, compileErrors, mapper, true, Optional.of(plans));
    }

    private static void register(
            ToolRegistry registry,
            CodeIntel intel,
            CodeFacts facts,
            GitObjects git,
            Optional<? extends dev.joao.skeptic.core.code.CompileErrorSource> compileErrors,
            ObjectMapper mapper,
            boolean pendingTools,
            Optional<PlanTools.Sources> plans) {
        Optional<dev.joao.skeptic.core.code.CompileErrorSource> errors =
                compileErrors.map(dev.joao.skeptic.core.code.CompileErrorSource.class::cast);
        for (Map.Entry<String, JsonNode> tool : ToolContract.tools(mapper).entrySet()) {
            String name = tool.getKey();
            boolean wanted = NAV_TOOLS.contains(name)
                    || (pendingTools
                            && PENDING_TOOLS.contains(name)
                            && plans.map(p -> PlanTools.serves(name, p)).orElse(true));
            if (!wanted) {
                continue;
            }
            ToolHandler handler = switch (name) {
                case "symbol" -> inSnapshot(facts, intel, (i, f) -> new SymbolHandler(f, mapper));
                case "definition" -> inSnapshot(facts, intel, (i, f) -> new DefinitionHandler(i, f, mapper));
                case "callers" -> inSnapshot(facts, intel, (i, f) -> new CallersHandler(i, f, mapper));
                case "callees" -> inSnapshot(facts, intel, (i, f) -> new CalleesHandler(i, f, mapper));
                case "overrides" -> inSnapshot(facts, intel, (i, f) -> new OverridesHandler(i, f, mapper));
                case "paths_to_entry_points" -> inSnapshot(facts, intel, (i, f) -> new PathsHandler(i, f, mapper));
                case "call_graph_diff" ->
                    wholeDiffFirst(
                            intel, facts, inSnapshot(facts, intel, (i, f) -> new GraphDiffHandler(i, f, mapper)));
                // The snapshot's own compile errors when its facts hold them, read on its connection: the call
                // already holds a reader and must not wait for a second (wave M3b review, N20-1)
                case "compile_errors" ->
                    inSnapshot(
                            facts,
                            intel,
                            (i, f) -> new CompileErrorsHandler(
                                    errors.map(e -> f.compileErrors().orElse(e)), f, mapper));
                case "tests_for" -> inSnapshot(facts, intel, (i, f) -> new TestsForHandler(i, f, git, mapper));
                // WF-5: the stored plan and the overlay, else not available as before M4
                default -> plans.map(p -> PlanTools.handler(name, p, mapper)).orElseGet(() -> new NotYetHandler(name));
            };
            JsonNode definition = tool.getValue();
            registry.register(name, definition.path("inputSchema"), definition.path("outputSchema"), handler);
        }
    }

    /**
     * A {@code call_graph_diff} with no symbol asks for the whole-commit diff once before its snapshot, on the root
     * instance, which waits for a parallel call of the same pair without holding a read connection and keeps what it
     * computed. The handler's own call in its snapshot then answers the kept diff at once. Before, every waiter held
     * its reader for the whole wait (wave UXa review, F22-4). Only when both commits are ready: a diff of a commit not
     * indexed is the handler's error, and costs nothing to ask.
     */
    static ToolHandler wholeDiffFirst(CodeIntel intel, CodeFacts facts, ToolHandler handler) {
        return (scope, args) -> {
            if (!args.has("symbol")) {
                try {
                    if (ready(facts, scope.base()) && ready(facts, scope.head())) {
                        intel.graphDiff(scope.base(), scope.head(), Optional.empty());
                    }
                } catch (IndexBusyException e) {
                    // The handler's own snapshot says so
                }
            }
            return handler.execute(scope, args);
        };
    }

    private static boolean ready(CodeFacts facts, dev.joao.skeptic.core.model.CommitSha commit) {
        return facts.status(commit)
                .filter(s -> s.state() == dev.joao.skeptic.core.code.IndexStatus.State.READY)
                .isPresent();
    }

    /**
     * A handler whose whole call reads one {@link CodeFacts#snapshot}: its index gate, its {@link CodeIntel} queries
     * ({@link CodeIntel#reading}) and its lookups, so a re-index or a prune between them can't turn a ready commit
     * into {@code unknown_symbol} or an empty list (F18-1). An index whose read connections all stay busy is
     * {@code index_busy}, which says to try again, never an empty result (APP4-1).
     */
    static ToolHandler inSnapshot(
            CodeFacts facts, CodeIntel intel, BiFunction<CodeIntel, CodeFacts, ToolHandler> handler) {
        return (scope, args) -> {
            try {
                return facts.snapshot(f -> handler.apply(intel.reading(f), f).execute(scope, args));
            } catch (IndexBusyException e) {
                return ToolResult.error(
                        "index_busy",
                        "The code index is busy with other queries, so this call could not read it in time. This is"
                                + " not an empty result. Try again shortly, or use source and grep");
            }
        };
    }
}
