package dev.joao.skeptic.mcp.internal.plan;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.PlanSource;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** {@code unit(id)}: one unit's context bundle from the plan of the scope's PR at its pinned head. */
public final class UnitHandler implements ToolHandler {
    /** The most unit ids an {@code unknown_unit} error lists. */
    static final int IDS_LISTED = 50;

    private final PlanSource plans;
    private final ObjectMapper mapper;

    public UnitHandler(PlanSource plans, ObjectMapper mapper) {
        this.plans = plans;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<Plan> plan = plans.plan(scope.pr(), scope.head());
        if (plan.isEmpty()) {
            return PlanHandler.notAnalysed(scope);
        }
        String id = args.path("id").asString("");
        Optional<ReviewUnit> unit =
                plan.get().units().stream().filter(u -> u.id().equals(id)).findFirst();
        if (unit.isEmpty()) {
            String ids = plan.get().units().stream()
                    .limit(IDS_LISTED)
                    .map(ReviewUnit::id)
                    .collect(Collectors.joining(", "));
            return ToolResult.error(
                    "unknown_unit",
                    "The plan has no unit " + mapper.writeValueAsString(PlanText.clean(id, 40)) + ". Its units: "
                            + (ids.isEmpty() ? "none" : ids)
                            + (plan.get().units().size() > IDS_LISTED ? " and more" : "") + ". Call plan for them.");
        }
        try {
            JsonNode bundle = mapper.readTree(unit.get().bundleJson());
            if (!bundle.isObject()) {
                return unreadable(id);
            }
            return ToolResult.success(bundle);
        } catch (JacksonException e) {
            return unreadable(id);
        }
    }

    private static ToolResult unreadable(String id) {
        return ToolResult.error(
                "unavailable",
                "The stored bundle of unit " + id + " could not be read. This is not an empty unit: run the analysis"
                        + " again, or read its files with source.");
    }
}
