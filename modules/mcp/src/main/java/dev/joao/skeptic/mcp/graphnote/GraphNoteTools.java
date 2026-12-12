package dev.joao.skeptic.mcp.graphnote;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.mcp.internal.graphnote.SubmitGraphNoteHandler;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Registers {@code submit_graph_note} (REF-4, {@code docs/design/code-refs-and-annotations.md} §4) into a run's
 * registry, with the contract's schemas. One registration per run kind: the kind fixes the cap the store enforces, and
 * the scope each call passes fixes the PR, the job and the commits, so no argument can name them.
 *
 * <p>The handler reads only the code index and writes only to the {@link GraphNoteSink}. Nothing it does reaches a
 * finding, the review file or the overlay.
 */
public final class GraphNoteTools {
    /** The tool's name. */
    public static final String TOOL = "submit_graph_note";

    private GraphNoteTools() {}

    /**
     * The runs the contract serves the tool to, its {@code runs}, upper-cased as {@link GraphNoteSink.Run} names.
     *
     * @throws IllegalStateException when the contract has no {@value #TOOL} of kind {@code note}
     */
    public static List<GraphNoteSink.Run> runs(ObjectMapper mapper) {
        JsonNode tool = definition(mapper);
        List<GraphNoteSink.Run> runs = new ArrayList<>();
        tool.path("runs")
                .forEach(r -> runs.add(GraphNoteSink.Run.valueOf(r.asString().toUpperCase(Locale.ROOT))));
        return List.copyOf(runs);
    }

    /**
     * Adds {@value #TOOL} to {@code registry} for runs of kind {@code run}.
     *
     * @throws IllegalStateException when the contract does not serve the tool to that kind of run
     */
    public static void register(
            ToolRegistry registry,
            GraphNoteSink.Run run,
            GraphNoteSink sink,
            CodeIntel intel,
            CodeFacts facts,
            ObjectMapper mapper) {
        if (!runs(mapper).contains(run)) {
            throw new IllegalStateException("the contract does not serve " + TOOL + " to " + run + " runs");
        }
        JsonNode tool = definition(mapper);
        registry.register(
                TOOL,
                tool.path("inputSchema"),
                tool.path("outputSchema"),
                new SubmitGraphNoteHandler(run, sink, intel, facts, mapper));
    }

    private static JsonNode definition(ObjectMapper mapper) {
        JsonNode tool = ToolContract.tools(mapper).get(TOOL);
        if (tool == null || !"note".equals(tool.path("kind").asString())) {
            throw new IllegalStateException("the contract has no note tool " + TOOL);
        }
        return tool;
    }
}
