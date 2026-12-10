package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Comparator;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code call_graph_diff(symbol?)}: call edges added and removed between the review's merge-base and head, never
 * any other pair of commits. When either side is not indexed the answer is an error naming it, never two empty
 * lists.
 */
public final class GraphDiffHandler implements ToolHandler {
    private static final Comparator<Edge> ORDER =
            Comparator.comparing(Edge::from).thenComparing(Edge::to).thenComparing(Edge::kind);

    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public GraphDiffHandler(CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
        this.intel = intel;
        this.facts = facts;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<SymbolId> symbol = Optional.empty();
        if (args.has("symbol")) {
            Nav.Parsed<SymbolId> parsed = Nav.symbol(args, "symbol");
            if (parsed.error().isPresent()) {
                return parsed.error().get();
            }
            symbol = parsed.value();
        }
        for (Side side : Side.values()) {
            Optional<ToolResult> notReady = Nav.notReady(facts, Nav.at(scope, side));
            if (notReady.isPresent()) {
                return notReady.get();
            }
        }
        GraphDiff diff = intel.graphDiff(scope.base(), scope.head(), symbol);
        // Ready a moment ago but not to the diff: the index changed in between. The empty sets say nothing
        for (Side side : Side.values()) {
            Nav.Pinned at = Nav.at(scope, side);
            if (diff.notReady().contains(at.commit())) {
                return Nav.notReady(facts, at)
                        .orElseGet(() -> ToolResult.error(
                                "indexing",
                                "The " + at.label() + " changed while the call graph diff ran, so it is not"
                                        + " available. This is not an empty result. Try again later",
                                "side=" + side + " commit=" + at.commit().hex()));
            }
        }

        ObjectNode result = mapper.createObjectNode();
        symbol.ifPresent(s -> result.put("symbol", s.value()));
        result.put("base", scope.base().hex());
        result.put("head", scope.head().hex());
        edges(result.putArray("added"), diff.added());
        edges(result.putArray("removed"), diff.removed());
        Nav.truncated(
                result,
                diff.truncated(),
                "The diff stopped at its limit, so these lists are incomplete or empty and do not show the whole"
                        + " change."
                        + (symbol.isPresent()
                                ? " Even this one method's diff ran out of time: read its callers and callees instead."
                                : " Pass a symbol to diff one method."));
        for (Side side : Side.values()) {
            Nav.skippedNote(facts, Nav.at(scope, side))
                    .ifPresent(note -> Nav.note(
                            result, note + " An edge from a file skipped on one side only reads as added or removed."));
        }
        if (diff.complete() && diff.added().isEmpty() && diff.removed().isEmpty()) {
            Nav.note(
                    result,
                    "No call edge changed"
                            + symbol.map(s -> " from or to " + Nav.quote(s.value()))
                                    .orElse("")
                            + ". Moving a call within a method is not a change.");
        }
        return ToolResult.success(result);
    }

    private static void edges(ArrayNode out, Set<Edge> edges) {
        edges.stream()
                .sorted(ORDER)
                .forEach(edge -> out.addObject()
                        .put("from", edge.from().value())
                        .put("to", edge.to().value())
                        .put("kind", Nav.wire(edge.kind())));
    }
}
