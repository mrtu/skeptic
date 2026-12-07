package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.internal.read.Blobs;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the history tool. Returns git log and blame summary for a file.
 */
public final class HistoryHandler implements ToolHandler {
    private static final int LOG_LIMIT = 50;
    private final GitObjects git;
    private final ObjectMapper mapper;

    public HistoryHandler(GitObjects git, ObjectMapper mapper) {
        this.git = git;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        String pathStr = args.get("path").stringValue();
        String sideStr = args.get("side").stringValue();

        // Validate path
        Optional<ToolResult> pathError = PathValidator.validatePath(pathStr);
        if (pathError.isPresent()) {
            return pathError.get();
        }

        // Validate side
        Side side;
        try {
            side = Side.valueOf(sideStr);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("invalid_side", "Side must be BASE or HEAD");
        }

        CommitSha commit = side == Side.BASE ? scope.base() : scope.head();
        RepoPath path = RepoPath.of(pathStr);

        // One read, refused before loading when the blob is over the limit
        Blobs.Blob blob = Blobs.read(git, commit, path, SourceHandler.MAX_BLOB_BYTES);
        if (blob instanceof Blobs.Blob.Missing) {
            return ToolResult.error("not_found", "File not found: " + path + " at " + sideStr);
        }

        ObjectNode result = mapper.createObjectNode();
        result.put("path", pathStr);
        result.put("side", sideStr);
        result.put("commit", commit.hex());

        // Get log
        List<LogEntry> log = git.log(commit, path, LOG_LIMIT);
        ArrayNode commits = result.putArray("commits");
        for (LogEntry entry : log) {
            ObjectNode commitNode = commits.addObject();
            commitNode.put("sha", entry.commit().hex());
            commitNode.put("date", entry.timestamp().toString());
            commitNode.put("author", entry.author());
            commitNode.put("subject", entry.summary());
        }

        // Blame the first 1000 lines. Blame is optional in the output, so a file over the limit has none
        try {
            byte[] content = blob instanceof Blobs.Blob.Content c ? c.bytes() : new byte[0];
            String text = new String(content, StandardCharsets.UTF_8);
            int lineCount = Math.min(1000, SourceHandler.lines(text).size());

            if (lineCount > 0) {
                List<BlameLine> blame = git.blame(commit, path, new LineRange(1, lineCount));

                // Extract unique authors
                Set<String> authors = blame.stream().map(BlameLine::author).collect(Collectors.toSet());

                ObjectNode blameNode = result.putObject("blame");
                blameNode.set("authors", mapper.valueToTree(authors));
                // Note: lastChanged would require looking up commit timestamps, which GitObjects doesn't support
                // The output schema makes it optional, so we omit it
            }
        } catch (Exception e) {
            // Blame can fail on binary files or other edge cases - just omit it
        }

        return ToolResult.success(result);
    }
}
