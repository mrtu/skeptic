package dev.joao.skeptic.mcp.submit;

import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.mcp.internal.schema.ToolContract;
import dev.joao.skeptic.mcp.internal.submit.DiffCache;
import dev.joao.skeptic.mcp.internal.submit.FindingQuota;
import dev.joao.skeptic.mcp.internal.submit.HintQuota;
import dev.joao.skeptic.mcp.internal.submit.OverlayProposalHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitDispositionHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitFindingHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitHintHandler;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Registers the submission and proposal tools of DESIGN §8.2 into a {@link ToolRegistry}, with the input and
 * output schemas of {@code contracts/mcp-tools.json}. The registry checks the schema and the {@code validation}
 * blocks, the handlers check anchors, ids and flow against the review's commits.
 *
 * <p>Handlers reach only the {@link SubmissionSink}, the {@link ProposalSink} and the read-only git ports. No
 * tool can enqueue a job, export, promote or apply anything (DESIGN §8).
 */
public final class SubmitTools {
    /** The submission tools, always registered. */
    public static final Set<String> SUBMIT_TOOLS = Set.of("submit_finding", "submit_disposition", "submit_hint");

    /** The overlay proposal tools, registered only when the overlay feature is on (M4). */
    public static final Set<String> OVERLAY_TOOLS =
            Set.of("overlay_finding", "overlay_learn", "overlay_flow", "overlay_flag");

    private SubmitTools() {}

    private static ToolHandler overlay(
            ProposalKind kind, ProposalSink proposals, GitObjects git, DiffSource diffs, ObjectMapper mapper) {
        return new OverlayProposalHandler(kind, proposals, git, diffs, mapper);
    }

    /** Registers the submission tools only. The overlay tools stay unadvertised until M4. */
    public static void register(
            ToolRegistry registry,
            SubmissionSink submissions,
            ProposalSink proposals,
            GitObjects git,
            DiffSource diffs,
            ObjectMapper mapper) {
        register(registry, submissions, proposals, git, diffs, mapper, false);
    }

    /**
     * Registers the submission tools, and the overlay proposal tools when {@code overlayTools} is true.
     *
     * @param overlayTools the {@code skeptic.features.overlay} flag, off by default
     */
    public static void register(
            ToolRegistry registry,
            SubmissionSink submissions,
            ProposalSink proposals,
            GitObjects git,
            DiffSource diffs,
            ObjectMapper mapper,
            boolean overlayTools) {
        register(registry, submissions, proposals, git, diffs, mapper, overlayTools, StoredCounts.NONE);
    }

    /**
     * Registers the tools as above, with each job's hint and finding counts starting from {@code stored}, so the
     * per-job caps survive a restart (F3-5).
     *
     * @param stored what each job has already stored, {@link StoredCounts#NONE} to count in this process only
     */
    public static void register(
            ToolRegistry registry,
            SubmissionSink submissions,
            ProposalSink proposals,
            GitObjects git,
            DiffSource diffs,
            ObjectMapper mapper,
            boolean overlayTools,
            StoredCounts stored) {
        // One diff per (base, head) for every call of every tool registered here, and one quota of each kind
        DiffSource cached = new DiffCache(diffs);
        HintQuota quota = new HintQuota(HintQuota.DEFAULT_MAX_PER_JOB, stored::hints);
        FindingQuota findingQuota = new FindingQuota(FindingQuota.DEFAULT_MAX_PER_JOB, stored::findings);
        for (JsonNode tool : ToolContract.tools(mapper).values()) {
            String name = tool.path("name").stringValue();
            boolean wanted = SUBMIT_TOOLS.contains(name) || (overlayTools && OVERLAY_TOOLS.contains(name));
            if (!wanted) {
                continue;
            }
            ToolHandler handler = switch (name) {
                case "submit_finding" -> new SubmitFindingHandler(submissions, git, cached, mapper, findingQuota);
                case "submit_disposition" -> new SubmitDispositionHandler(submissions, mapper);
                case "submit_hint" -> new SubmitHintHandler(submissions, git, cached, mapper, quota);
                case "overlay_finding" -> overlay(ProposalKind.FINDING, proposals, git, cached, mapper);
                case "overlay_learn" -> overlay(ProposalKind.LEARN, proposals, git, cached, mapper);
                case "overlay_flow" -> overlay(ProposalKind.FLOW, proposals, git, cached, mapper);
                case "overlay_flag" -> overlay(ProposalKind.FLAG, proposals, git, cached, mapper);
                default -> throw new IllegalStateException("no handler for " + name);
            };
            registry.register(name, tool.path("inputSchema"), tool.path("outputSchema"), handler);
        }
    }
}
