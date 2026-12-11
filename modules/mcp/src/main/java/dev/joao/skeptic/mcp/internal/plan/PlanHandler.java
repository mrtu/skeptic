package dev.joao.skeptic.mcp.internal.plan;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.PlanSource;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.VerifierVerdict;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code plan()}: the stored plan of the scope's PR at its pinned head. Nothing else is reachable: the PR and the head
 * come from the scope alone.
 */
public final class PlanHandler implements ToolHandler {
    /** The longest user context handed on, in code points: the API's limit (UX §3.5). */
    static final int CONTEXT_MAX = 2_000;

    /** The most messages listed for one PR-wide signal kind. */
    static final int MESSAGES_PER_KIND = 20;

    /** The longest signal message, in code points, as ANA-3 cuts them. */
    static final int MESSAGE_MAX = 500;

    private final PlanSource plans;
    private final PlanTools.PlanIndexes indexes;
    private final PlanTools.UserContexts contexts;
    private final ObjectMapper mapper;

    public PlanHandler(
            PlanSource plans, PlanTools.PlanIndexes indexes, PlanTools.UserContexts contexts, ObjectMapper mapper) {
        this.plans = plans;
        this.indexes = indexes;
        this.contexts = contexts;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<Plan> found = plans.plan(scope.pr(), scope.head());
        if (found.isEmpty()) {
            return notAnalysed(scope);
        }
        Plan plan = found.get();
        ObjectNode out = mapper.createObjectNode();
        ArrayNode units = out.putArray("units");
        for (ReviewUnit unit : plan.units()) {
            units.add(unit(unit));
        }
        out.set("signals", prWide(plan.signals()));
        ArrayNode pending = out.putArray("pendingDecisions");
        plan.pendingDecisions().forEach(pending::add);
        ArrayNode verdicts = out.putArray("verdicts");
        for (VerifierVerdict v : plan.verdicts()) {
            verdicts.addObject()
                    .put("findingId", v.findingId())
                    .put("verdict", v.verdict())
                    .put("rationale", PlanText.clean(v.rationale(), MESSAGE_MAX));
        }
        out.set("stories", PlanText.MAPPER.valueToTree(plan.stories()));
        indexes.of(scope.pr(), scope.head()).ifPresent(index -> {
            ObjectNode node = out.putObject("index");
            node.put("base", index.base()).put("head", index.head()).put("available", index.available());
            if (!index.available()) {
                node.put(
                        "note",
                        "The code index was not available for this plan (merge-base " + index.base() + ", head "
                                + index.head() + "), so it was built from the diff and the text alone. Units list"
                                + " changed files, not symbols, and callers, entry points and tests are unknown, not"
                                + " absent.");
            }
        });
        contexts.of(scope.job())
                .map(text -> PlanText.clean(text, CONTEXT_MAX).strip())
                .filter(text -> !text.isEmpty())
                .ifPresent(text -> out.put("userContext", text));
        return ToolResult.success(out);
    }

    static ToolResult notAnalysed(ReviewScope scope) {
        return ToolResult.error(
                "not_analysed",
                "Analysis has not run for this head (" + scope.head().shortHex() + ") yet, so there is no plan. This"
                        + " is not an empty plan: review the diff file by file with source, symbol, callers and"
                        + " facts.");
    }

    private ObjectNode unit(ReviewUnit unit) {
        ObjectNode node = mapper.createObjectNode()
                .put("id", unit.id())
                .put("position", unit.position())
                .put("risk", unit.risk())
                .put("title", PlanText.clean(unit.title(), MESSAGE_MAX));
        ArrayNode symbols = node.putArray("symbols");
        unit.symbols().stream().map(SymbolId::value).forEach(symbols::add);
        ArrayNode files = node.putArray("files");
        unit.paths().stream().map(RepoPath::value).forEach(files::add);
        ArrayNode signals = node.putArray("signals");
        unit.signals().forEach(s -> signals.add(describe(s)));
        return node;
    }

    /** One line per signal: kind, where, then the message, which ANA-3 already quotes. */
    static String describe(Signal signal) {
        StringBuilder text = new StringBuilder(signal.kind());
        signal.path().ifPresent(p -> {
            text.append(" at ").append(p.value());
            signal.line().ifPresent(l -> text.append(':').append(l));
        });
        return text.append(": ")
                .append(PlanText.clean(signal.message(), MESSAGE_MAX))
                .toString();
    }

    /** PR-wide signals by kind, in the plan's order, with a count and the first messages of each. */
    private ArrayNode prWide(List<Signal> signals) {
        Map<String, ObjectNode> byKind = new LinkedHashMap<>();
        ArrayNode out = mapper.createArrayNode();
        for (Signal s : signals) {
            ObjectNode node = byKind.computeIfAbsent(s.kind(), kind -> {
                ObjectNode created = out.addObject().put("kind", kind).put("weight", s.weight());
                created.put("count", 0);
                created.putArray("messages");
                return created;
            });
            node.put("count", node.get("count").asInt() + 1);
            ArrayNode messages = (ArrayNode) node.get("messages");
            if (messages.size() < MESSAGES_PER_KIND) {
                messages.add(describe(s));
            }
        }
        return out;
    }
}
