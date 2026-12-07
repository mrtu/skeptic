package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Output of the submission and proposal tools, shaped by their output schemas in {@code contracts/mcp-tools.json}.
 * A rejection is a successful call whose status says {@code rejected}: the agent reads the errors and resubmits.
 * Every string, including echoes of untrusted text, is a JSON value.
 */
final class Results {
    static final String ACCEPTED = "accepted";
    static final String REJECTED = "rejected";
    static final String QUEUED = "queued";

    private Results() {}

    static ToolResult submission(ObjectMapper mapper, SubmissionResult result) {
        return switch (result) {
            case SubmissionResult.Accepted a -> {
                ObjectNode out =
                        mapper.createObjectNode().put("status", ACCEPTED).put("key", a.key());
                yield ToolResult.success(out);
            }
            case SubmissionResult.Rejected r -> rejected(mapper, r.errors());
        };
    }

    static ToolResult rejected(ObjectMapper mapper, List<String> errors) {
        ObjectNode out = mapper.createObjectNode().put("status", REJECTED);
        ArrayNode list = out.putArray("errors");
        errors.forEach(list::add);
        return ToolResult.success(out);
    }

    static ToolResult proposal(ObjectMapper mapper, ProposalResult result) {
        return switch (result) {
            case ProposalResult.Queued q ->
                ToolResult.success(
                        mapper.createObjectNode().put("status", QUEUED).put("id", q.id()));
            case ProposalResult.Rejected r -> proposalRejected(mapper, r.reasons());
        };
    }

    static ToolResult proposalRejected(ObjectMapper mapper, List<String> reasons) {
        ObjectNode out = mapper.createObjectNode().put("status", REJECTED);
        ArrayNode list = out.putArray("reasons");
        reasons.forEach(list::add);
        return ToolResult.success(out);
    }

    /** The scope's commits could not be diffed. An infrastructure fault, not something the agent can fix. */
    static ToolResult unavailable() {
        return ToolResult.error(
                "unavailable",
                "The PR diff for this review's commits is not available on Skeptic's side, for example because it is"
                        + " too large or took too long, so anchors cannot be checked. Calling again within "
                        + DiffCache.FAILURE_TTL.toSeconds() + " seconds gives the same answer");
    }
}
