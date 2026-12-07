package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the github_threads tool. Returns review threads from the sync snapshot.
 * Untrusted text is returned as data fields, never concatenated.
 */
public final class GithubThreadsHandler implements ToolHandler {
    private final PrSnapshots snapshots;
    private final ObjectMapper mapper;

    public GithubThreadsHandler(PrSnapshots snapshots, ObjectMapper mapper) {
        this.snapshots = snapshots;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<PrSnapshot> pinned = Pinned.snapshot(snapshots, scope);
        if (pinned.isEmpty()) {
            return Pinned.noSnapshot(scope);
        }
        PrSnapshot snapshot = pinned.get();

        ObjectNode result = mapper.createObjectNode();
        ArrayNode threads = result.putArray("threads");

        for (ReviewThread thread : snapshot.context().threads()) {
            ObjectNode threadNode = threads.addObject();
            threadNode.put("id", thread.id());
            // A thread on the whole PR has no path or line, and the output schema makes both optional
            thread.path().ifPresent(p -> threadNode.put("path", p.value()));
            thread.line().filter(line -> line >= 1).ifPresent(line -> threadNode.put("line", line));
            threadNode.put("resolved", thread.resolved());

            ArrayNode comments = threadNode.putArray("comments");
            for (ThreadComment comment : thread.comments()) {
                ObjectNode commentNode = comments.addObject();
                commentNode.put("author", comment.author());
                commentNode.put("body", comment.body()); // Untrusted text as data field
                commentNode.put("createdAt", comment.createdAt().toString());
            }
        }

        return ToolResult.success(result);
    }
}
