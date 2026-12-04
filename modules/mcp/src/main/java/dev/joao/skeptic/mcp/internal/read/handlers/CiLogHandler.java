package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.mcp.internal.read.OutputTrimmer;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the ci_log tool. Returns log excerpts from failing CI checks.
 * Untrusted log text is returned as a data field.
 */
public final class CiLogHandler implements ToolHandler {
    private final PrSnapshots snapshots;
    private final ObjectMapper mapper;

    public CiLogHandler(PrSnapshots snapshots, ObjectMapper mapper) {
        this.snapshots = snapshots;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        String checkName = args.get("check").stringValue();

        PrSnapshot snapshot = snapshots
                .at(scope.pr(), scope.head())
                .orElseGet(() -> snapshots.latest(scope.pr()).orElse(null));

        if (snapshot == null) {
            return ToolResult.error("not_found", "No snapshot found for PR " + scope.pr());
        }

        CiCheck check = snapshot.context().ciChecks().stream()
                .filter(c -> c.name().equals(checkName))
                .findFirst()
                .orElse(null);

        if (check == null) {
            return ToolResult.error("not_found", "Check not found: " + checkName);
        }

        // Combine log excerpts
        String excerpt = String.join("\n", check.logExcerpts());
        int lines = check.logExcerpts().size();
        boolean truncated = excerpt.contains("[truncated]");

        // Trim if needed
        excerpt = OutputTrimmer.trimText(excerpt, OutputTrimmer.defaultBudget());

        ObjectNode result = mapper.createObjectNode();
        result.put("check", checkName);
        result.put("excerpt", excerpt); // Untrusted text as data field
        result.put("lines", lines);
        result.put("truncated", truncated);

        return ToolResult.success(result);
    }
}
