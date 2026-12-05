package dev.joao.skeptic.mcp.submit;

import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.mcp.internal.submit.OverlayProposalHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitDispositionHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitFindingHandler;
import dev.joao.skeptic.mcp.internal.submit.SubmitHintHandler;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import java.io.IOException;
import java.io.InputStream;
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
        JsonNode contract = loadContract(mapper);
        for (JsonNode tool : contract.path("tools")) {
            String name = tool.path("name").stringValue();
            boolean wanted = SUBMIT_TOOLS.contains(name) || (overlayTools && OVERLAY_TOOLS.contains(name));
            if (!wanted) {
                continue;
            }
            ToolHandler handler = switch (name) {
                case "submit_finding" -> new SubmitFindingHandler(submissions, git, diffs, mapper);
                case "submit_disposition" -> new SubmitDispositionHandler(submissions, mapper);
                case "submit_hint" -> new SubmitHintHandler(submissions, git, diffs, mapper);
                case "overlay_finding" -> overlay(ProposalKind.FINDING, proposals, git, diffs, mapper);
                case "overlay_learn" -> overlay(ProposalKind.LEARN, proposals, git, diffs, mapper);
                case "overlay_flow" -> overlay(ProposalKind.FLOW, proposals, git, diffs, mapper);
                case "overlay_flag" -> overlay(ProposalKind.FLAG, proposals, git, diffs, mapper);
                default -> throw new IllegalStateException("no handler for " + name);
            };
            registry.register(name, tool.path("inputSchema"), tool.path("outputSchema"), handler);
        }
    }

    private static JsonNode loadContract(ObjectMapper mapper) {
        try (InputStream in = SubmitTools.class.getClassLoader().getResourceAsStream("mcp/mcp-tools.json")) {
            if (in == null) {
                throw new IllegalStateException("mcp/mcp-tools.json not found on the classpath");
            }
            return mapper.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load mcp/mcp-tools.json", e);
        }
    }
}
