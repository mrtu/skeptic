package dev.joao.skeptic.mcp.plan;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.plan.PlanSource;
import dev.joao.skeptic.mcp.internal.plan.OverlayHandler;
import dev.joao.skeptic.mcp.internal.plan.PlanHandler;
import dev.joao.skeptic.mcp.internal.plan.UnitHandler;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code plan}, {@code unit} and {@code overlay} tools of DESIGN §8.1 (WF-5), over the stored plan and the overlay.
 *
 * <ul>
 *   <li>{@code plan()}: the plan of the job's PR at its pinned head, and nothing else: no argument names a PR or a
 *       commit. A head not analysed yet is the error {@code not_analysed}, never an empty plan. The output carries the
 *       user's own guidance for the review ({@code userContext}, UX §3.5) when the job has some, and the index sides
 *       the plan was built with ({@code index}) when known.
 *   <li>{@code unit(id)}: one unit's context bundle from the same plan. An id the plan does not have is
 *       {@code unknown_unit}, naming the ids it has.
 *   <li>{@code overlay(symbol or module)}: the overlay's notes viewed at the job's merge-base, trimmed, its text
 *       returned as data. Served only with an overlay.
 * </ul>
 */
public final class PlanTools {
    /** The tools registered here. */
    public static final Set<String> TOOLS = Set.of("plan", "unit", "overlay");

    /**
     * The user's own text for a review job: the REVIEW job's {@code params.context} (UX §3.5). Untrusted.
     */
    @FunctionalInterface
    public interface UserContexts {
        /** No job has any. */
        UserContexts NONE = job -> Optional.empty();

        Optional<String> of(JobId job);
    }

    /**
     * The index sides a stored plan was built with.
     *
     * @param base the merge-base's index state when the plan was built: {@code READY}, {@code FAILED}...
     * @param head the head's
     */
    public record PlanIndex(String base, String head) {
        /** True when both sides were indexed, so the plan's symbols, callers and entry points are known. */
        public boolean available() {
            return "READY".equals(base) && "READY".equals(head);
        }
    }

    /** What the store knows of a plan's index sides. */
    @FunctionalInterface
    public interface PlanIndexes {
        /** Nothing known. */
        PlanIndexes NONE = (pr, head) -> Optional.empty();

        Optional<PlanIndex> of(PrNumber pr, CommitSha head);
    }

    /**
     * What the tools read.
     *
     * @param plans the stored plans
     * @param indexes the index sides each plan was built with, {@link PlanIndexes#NONE} when unknown
     * @param overlay the overlay, absent when none is configured
     * @param contexts the user's text for each review job
     */
    public record Sources(
            PlanSource plans, PlanIndexes indexes, Optional<OverlayQuery> overlay, UserContexts contexts) {
        /** Plans only: no index sides, overlay or user text. */
        public static Sources of(PlanSource plans) {
            return new Sources(plans, PlanIndexes.NONE, Optional.empty(), UserContexts.NONE);
        }

        /** The plans, with the index sides when the source also knows them. */
        public static Sources of(PlanSource plans, Optional<OverlayQuery> overlay, UserContexts contexts) {
            PlanIndexes indexes = plans instanceof PlanIndexes known ? known : PlanIndexes.NONE;
            return new Sources(plans, indexes, overlay, contexts);
        }
    }

    private PlanTools() {}

    /**
     * Registers the tools the sources serve with the contract's schemas: {@code plan} and {@code unit}, and
     * {@code overlay} when there is an overlay, so the agent is not offered a tool that can only say it has nothing.
     */
    public static void register(ToolRegistry registry, Sources sources, ObjectMapper mapper) {
        for (var tool : ToolContract.tools(mapper).entrySet()) {
            if (serves(tool.getKey(), sources)) {
                JsonNode definition = tool.getValue();
                registry.register(
                        tool.getKey(),
                        definition.path("inputSchema"),
                        definition.path("outputSchema"),
                        handler(tool.getKey(), sources, mapper));
            }
        }
    }

    /** Whether {@code tool} is one of {@link #TOOLS} the sources can answer: {@code overlay} only with an overlay. */
    public static boolean serves(String tool, Sources sources) {
        return TOOLS.contains(tool)
                && (!tool.equals("overlay") || sources.overlay().isPresent());
    }

    /** The handler of one of {@link #TOOLS}. */
    public static ToolHandler handler(String tool, Sources sources, ObjectMapper mapper) {
        return switch (tool) {
            case "plan" -> new PlanHandler(sources.plans(), sources.indexes(), sources.contexts(), mapper);
            case "unit" -> new UnitHandler(sources.plans(), mapper);
            case "overlay" -> new OverlayHandler(sources.overlay(), mapper);
            default -> throw new IllegalArgumentException("not a plan tool: " + tool);
        };
    }
}
