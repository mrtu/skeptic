package dev.joao.skeptic.mcp.ask;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import dev.joao.skeptic.mcp.internal.submit.AskHandlers;
import dev.joao.skeptic.mcp.internal.submit.BoundAskRegistry;
import dev.joao.skeptic.mcp.internal.submit.DiffCache;
import dev.joao.skeptic.mcp.nav.NavTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tool set of an agent's turn on one finding (THR §2.3): the read and navigation tools a review has, but
 * {@code plan}, {@code unit} and {@code overlay}, plus {@code thread_reply} and the six {@code propose_*} tools. No
 * {@code submit_*} or {@code overlay_*} tool is in it, and no tool in it takes a PR, commit or finding argument: the
 * registry is bound to one {@link AskScope}, which the transport resolves from the job's bearer token.
 *
 * <p>The handlers write only to the {@link AskSink}, and read only git objects at the scope's commits, the PR's sync
 * snapshot and facts at its pinned head, and the code index. No tool writes the review file, exports, enqueues a job
 * or reaches anything outside Skeptic.
 */
public final class AskTools {
    /** The read and navigation tools an ask shares with a review. */
    public static final Set<String> READ_TOOLS = Set.of(
            "github_pr",
            "github_threads",
            "github_checks",
            "ci_log",
            "linear_issue",
            "facts",
            "source",
            "grep",
            "history",
            "symbol",
            "definition",
            "callers",
            "callees",
            "overrides",
            "paths_to_entry_points",
            "call_graph_diff",
            "compile_errors",
            "tests_for");

    /** {@code thread_reply} and the {@code propose_*} tools, the contract's tools of kind {@code ask}. */
    public static final Set<String> ASK_ONLY_TOOLS = Stream.concat(
                    Stream.of("thread_reply"),
                    Arrays.stream(ProposalKind.values()).map(ProposalKind::tool))
            .collect(Collectors.toUnmodifiableSet());

    /** Every tool an ask token is served, and the only ones. */
    public static final Set<String> TOOLS =
            Stream.concat(READ_TOOLS.stream(), ASK_ONLY_TOOLS.stream()).collect(Collectors.toUnmodifiableSet());

    private AskTools() {}

    /**
     * What the read and navigation tools read, as a review's registry is given them.
     *
     * @param compileErrors the index's compile errors. Empty and {@code compile_errors} answers {@code not_available}
     */
    public record Sources(
            PrSnapshots snapshots,
            FactsStore factsStore,
            GitObjects git,
            DiffSource diffs,
            CodeIntel intel,
            CodeFacts codeFacts,
            Optional<CompileErrorSource> compileErrors) {}

    /**
     * The registry of one ask job. Build it once per job: the PR diff the anchor checks need is computed once for
     * every call of its tools.
     *
     * @param scope the job's scope, the only one its calls are served for
     * @param sink where replies and proposals go
     * @param outputBudgetBytes largest tool output in bytes, at least {@link ReadTools#MIN_OUTPUT_BUDGET_BYTES}
     * @throws IllegalStateException when the contract does not define exactly {@link #TOOLS} for this set
     */
    public static AskToolRegistry createRegistry(
            AskScope scope, AskSink sink, Sources sources, ObjectMapper mapper, int outputBudgetBytes) {
        return createRegistry(scope, sink, sources, Optional.empty(), mapper, outputBudgetBytes);
    }

    /** {@link #TOOLS} and {@code submit_graph_note}: the tools of an ask that may leave graph notes (REF-4). */
    public static final Set<String> TOOLS_WITH_GRAPH_NOTES =
            Stream.concat(TOOLS.stream(), Stream.of(GraphNoteTools.TOOL)).collect(Collectors.toUnmodifiableSet());

    /**
     * The registry of one ask job, as {@link #createRegistry(AskScope, AskSink, Sources, ObjectMapper, int)}, and
     * with {@code graphNotes} also {@code submit_graph_note}, whose notes go there as a reply's (at most 10 per job).
     * The served set is then {@link #TOOLS_WITH_GRAPH_NOTES}, which the run's start-up check must expect.
     */
    public static AskToolRegistry createRegistry(
            AskScope scope,
            AskSink sink,
            Sources sources,
            Optional<GraphNoteSink> graphNotes,
            ObjectMapper mapper,
            int outputBudgetBytes) {
        ToolRegistry tools = ReadTools.createRegistry(
                sources.snapshots(), sources.factsStore(), sources.git(), mapper, outputBudgetBytes);
        NavTools.register(
                tools, sources.intel(), sources.codeFacts(), sources.git(), sources.compileErrors(), mapper, false);
        DiffSource cached = new DiffCache(sources.diffs());
        Map<String, JsonNode> contract = ToolContract.tools(mapper);
        for (String name : ASK_ONLY_TOOLS) {
            JsonNode definition = contract.get(name);
            if (definition == null || !"ask".equals(definition.path("kind").asString())) {
                throw new IllegalStateException("the contract has no ask tool " + name);
            }
            ToolHandler handler = name.equals("thread_reply")
                    ? AskHandlers.reply(scope, sink, mapper)
                    : AskHandlers.propose(kind(name), scope, sink, sources.git(), cached, mapper);
            tools.register(name, definition.path("inputSchema"), definition.path("outputSchema"), handler);
        }
        graphNotes.ifPresent(notes -> GraphNoteTools.register(
                tools, GraphNoteSink.Run.ASK, notes, sources.intel(), sources.codeFacts(), mapper));
        Set<String> expected = graphNotes.isPresent() ? TOOLS_WITH_GRAPH_NOTES : TOOLS;
        if (!tools.listTools().equals(expected)) {
            Set<String> difference = new TreeSet<>(tools.listTools());
            difference.removeAll(expected);
            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(tools.listTools());
            throw new IllegalStateException(
                    "ask tools differ from the set: extra " + difference + ", missing " + missing);
        }
        return new BoundAskRegistry(scope, tools);
    }

    private static ProposalKind kind(String tool) {
        return Arrays.stream(ProposalKind.values())
                .filter(k -> k.tool().equals(tool))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no proposal kind for " + tool));
    }
}
