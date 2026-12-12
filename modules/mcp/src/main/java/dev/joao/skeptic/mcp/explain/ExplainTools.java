package dev.joao.skeptic.mcp.explain;

import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteTools;
import dev.joao.skeptic.mcp.internal.explain.BoundExplainRegistry;
import dev.joao.skeptic.mcp.internal.explain.SubmitExplanationHandler;
import dev.joao.skeptic.mcp.internal.read.OutputBudget;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import dev.joao.skeptic.mcp.nav.NavTools;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The tool set of an explain job (AI-9, {@code docs/design/explain-mode.md} §7.1): the read tools
 * {@code submit_explanation}'s contract entry names in {@code reads} (code and the index at the pinned commits:
 * callers, definitions, symbol text), plus {@code submit_explanation}. No GitHub, Linear, CI or facts tool, no
 * {@code plan}, {@code unit} or {@code overlay}, no {@code submit_*} or {@code propose_*} tool but its own, no ask tool,
 * and no tool in it takes a PR or commit argument: the registry is bound to one {@link ExplainScope}, which the
 * transport resolves from the job's bearer token.
 *
 * <p>The submit handler writes only to the {@link ExplainSink}, and the read tools read only git objects at the
 * scope's commits and the code index. No tool writes a file, a finding or the overlay, enqueues a job or reaches
 * anything outside Skeptic.
 */
public final class ExplainTools {
    /** The one tool an explanation answers with. */
    public static final String SUBMIT = "submit_explanation";

    private ExplainTools() {}

    /**
     * Every tool an explain token is served, and the only ones: the contract's {@code reads} of {@link #SUBMIT}, then
     * {@link #SUBMIT}.
     *
     * @throws IllegalStateException when the contract has no {@link #SUBMIT} of kind {@code explain}, or its
     *     {@code reads} names a tool that is not a read tool
     */
    public static Set<String> tools() {
        return tools(ToolContract.tools(new ObjectMapper()));
    }

    private static Set<String> tools(Map<String, JsonNode> contract) {
        JsonNode submit = contract.get(SUBMIT);
        if (submit == null || !"explain".equals(submit.path("kind").asString())) {
            throw new IllegalStateException("the contract has no explain tool " + SUBMIT);
        }
        List<String> reads = new ArrayList<>();
        submit.path("reads").forEach(n -> reads.add(n.asString()));
        if (reads.isEmpty()) {
            throw new IllegalStateException(SUBMIT + " names no read tools");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String name : reads) {
            JsonNode definition = contract.get(name);
            if (definition == null || !"read".equals(definition.path("kind").asString())) {
                throw new IllegalStateException(SUBMIT + " reads " + name + ", which is not a read tool");
            }
            out.add(name);
        }
        out.add(SUBMIT);
        return Set.copyOf(out);
    }

    /**
     * The registry of one explain job.
     *
     * @param scope the job's scope, the only one its calls are served for
     * @param sink where the explanation goes
     * @param sources what the read tools read, as an ask's registry is given them. Its diffs and compile errors are
     *     not used: no tool an explanation is served reads them
     * @param outputBudgetBytes largest tool output in bytes, at least {@link ReadTools#MIN_OUTPUT_BUDGET_BYTES}
     * @throws IllegalStateException when the tools built differ from {@link #tools()}
     */
    public static ExplainToolRegistry createRegistry(
            ExplainScope scope,
            ExplainSink sink,
            AskTools.Sources sources,
            ObjectMapper mapper,
            int outputBudgetBytes) {
        return createRegistry(scope, sink, sources, Optional.empty(), mapper, outputBudgetBytes);
    }

    /**
     * {@link #tools()} and {@code submit_graph_note}, the tools of an explain job that may leave graph notes (REF-4).
     */
    public static Set<String> toolsWithGraphNotes() {
        Set<String> out = new LinkedHashSet<>(tools());
        out.add(GraphNoteTools.TOOL);
        return Set.copyOf(out);
    }

    /**
     * The registry of one explain job, as {@link #createRegistry(ExplainScope, ExplainSink, AskTools.Sources,
     * ObjectMapper, int)}, and with {@code graphNotes} also {@code submit_graph_note}, whose notes go there as an
     * explanation's (at most 200 per run). The served set is then {@link #toolsWithGraphNotes()}, which the run's
     * start-up check must expect.
     */
    public static ExplainToolRegistry createRegistry(
            ExplainScope scope,
            ExplainSink sink,
            AskTools.Sources sources,
            Optional<GraphNoteSink> graphNotes,
            ObjectMapper mapper,
            int outputBudgetBytes) {
        Map<String, JsonNode> contract = ToolContract.tools(mapper);
        Set<String> expected = new LinkedHashSet<>(tools(contract));
        if (graphNotes.isPresent()) {
            expected.add(GraphNoteTools.TOOL);
        }

        ToolRegistry all = ReadTools.createRegistry(
                sources.snapshots(), sources.factsStore(), sources.git(), mapper, outputBudgetBytes);
        NavTools.register(all, sources.intel(), sources.codeFacts(), sources.git(), Optional.empty(), mapper, false);

        ToolRegistry served =
                new ToolRegistryImpl(new OutputBudget(outputBudgetBytes, OutputBudget.DEFAULT_LINE_CHARS));
        for (String name : expected) {
            if (name.equals(SUBMIT) || name.equals(GraphNoteTools.TOOL)) {
                continue;
            }
            JsonNode input = all.getInputSchema(name)
                    .orElseThrow(() -> new IllegalStateException("no read tool " + name + " to serve"));
            JsonNode output = all.getOutputSchema(name).orElseThrow();
            served.register(name, input, output, (readScope, args) -> all.call(readScope, name, args));
        }
        // tools(contract) checked it is there
        JsonNode submit = java.util.Objects.requireNonNull(contract.get(SUBMIT));
        served.register(
                SUBMIT,
                submit.path("inputSchema"),
                submit.path("outputSchema"),
                SubmitExplanationHandler.of(
                        scope,
                        sink,
                        new SubmitExplanationHandler.Index(sources.intel(), sources.codeFacts(), sources.git()),
                        mapper));
        graphNotes.ifPresent(notes -> GraphNoteTools.register(
                served, GraphNoteSink.Run.EXPLAIN, notes, sources.intel(), sources.codeFacts(), mapper));

        if (!served.listTools().equals(expected)) {
            Set<String> extra = new TreeSet<>(served.listTools());
            extra.removeAll(expected);
            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(served.listTools());
            throw new IllegalStateException(
                    "explain tools differ from the set: extra " + extra + ", missing " + missing);
        }
        return new BoundExplainRegistry(scope, served);
    }
}
