package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the source tool. Returns lines of a file at BASE or HEAD.
 */
public final class SourceHandler implements ToolHandler {
    /** Largest blob the tool reads, 2 MiB. */
    public static final int MAX_BLOB_BYTES = 2 * 1024 * 1024;

    private final GitObjects git;
    private final ObjectMapper mapper;

    public SourceHandler(GitObjects git, ObjectMapper mapper) {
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

        // Read the blob
        byte[] content = git.blob(commit, path).orElse(null);
        if (content == null) {
            return ToolResult.error("not_found", "File not found: " + path + " at " + sideStr);
        }

        if (content.length > MAX_BLOB_BYTES) {
            // Larger files are generated or binary in practice, and would cost memory and context for nothing
            return ToolResult.error(
                    "too_large", "File is " + content.length + " bytes, over the " + MAX_BLOB_BYTES + " byte limit");
        }

        // Convert to text (assume UTF-8)
        String text = new String(content, StandardCharsets.UTF_8);
        String[] allLines = text.split("\n", -1);

        // Apply from/to range if specified
        int from = args.has("from") ? args.get("from").asInt() : 1;
        int to = args.has("to") ? args.get("to").asInt() : allLines.length;

        // Validate range
        if (from < 1 || to < 1 || from > to) {
            return ToolResult.error("invalid_range", "Invalid line range: from=" + from + " to=" + to);
        }

        // Clamp to file bounds
        from = Math.max(1, Math.min(from, allLines.length));
        to = Math.max(1, Math.min(to, allLines.length));

        ObjectNode result = mapper.createObjectNode();
        result.put("path", pathStr);
        result.put("side", sideStr);
        result.put("commit", commit.hex());

        ArrayNode lines = result.putArray("lines");
        for (int i = from - 1; i < to; i++) {
            ObjectNode lineNode = lines.addObject();
            lineNode.put("n", i + 1);
            lineNode.put("text", allLines[i]);
        }

        // Check if we need to trim
        if (lines.size() > 1000) {
            // Trim to first 1000 lines
            ObjectNode trimmed = mapper.createObjectNode();
            trimmed.put("path", pathStr);
            trimmed.put("side", sideStr);
            trimmed.put("commit", commit.hex());
            ArrayNode trimmedLines = trimmed.putArray("lines");
            for (int i = 0; i < 1000; i++) {
                trimmedLines.add(lines.get(i));
            }
            ObjectNode marker = trimmedLines.addObject();
            marker.put("_truncated", true);
            marker.put(
                    "_note",
                    "Truncated: " + (lines.size() - 1000) + " more lines. Use from/to to request a specific range.");
            return ToolResult.success(trimmed);
        }

        return ToolResult.success(result);
    }
}
