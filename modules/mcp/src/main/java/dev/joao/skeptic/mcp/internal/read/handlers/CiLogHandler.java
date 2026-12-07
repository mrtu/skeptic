package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the ci_log tool. Returns log excerpts from failing CI checks.
 * Untrusted log text is returned as a data field.
 *
 * <p>Sync does not record log excerpts yet. A check without any says so explicitly, with {@code recorded: false} and
 * a {@code note}, so an empty excerpt never reads as an empty log (wave 3 review, F2-3).
 */
public final class CiLogHandler implements ToolHandler {
    /** What the agent is told when no excerpt was recorded for a check. */
    public static final String NOT_RECORDED = "No log excerpt was recorded for this check at sync, so the log is"
            + " unknown, not empty. Skeptic does not record CI logs yet. Use github_checks for the failing jobs";

    private final PrSnapshots snapshots;
    private final ObjectMapper mapper;

    public CiLogHandler(PrSnapshots snapshots, ObjectMapper mapper) {
        this.snapshots = snapshots;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        String checkName = args.get("check").stringValue();

        Optional<PrSnapshot> pinned = Pinned.snapshot(snapshots, scope);
        if (pinned.isEmpty()) {
            return Pinned.noSnapshot(scope);
        }
        PrSnapshot snapshot = pinned.get();

        CiCheck check = snapshot.context().ciChecks().stream()
                .filter(c -> c.name().equals(checkName))
                .findFirst()
                .orElse(null);

        if (check == null) {
            return ToolResult.error("not_found", "Check not found: " + checkName);
        }

        // Combine log excerpts. The registry's output budget cuts the excerpt and then sets truncated, so the
        // flag depends only on trimming, never on what the (PR-controlled) log text says
        String excerpt = String.join("\n", check.logExcerpts());
        int lines = check.logExcerpts().size();

        ObjectNode result = mapper.createObjectNode();
        result.put("check", checkName);
        result.put("excerpt", excerpt); // Untrusted text as data field
        result.put("lines", lines);
        result.put("truncated", false);
        result.put("recorded", !check.logExcerpts().isEmpty());
        if (check.logExcerpts().isEmpty()) {
            result.put("note", NOT_RECORDED);
        }

        return ToolResult.success(result);
    }
}
