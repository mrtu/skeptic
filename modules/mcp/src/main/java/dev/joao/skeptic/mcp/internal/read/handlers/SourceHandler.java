package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.internal.read.Blobs;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the source tool. Returns lines of a file at BASE or HEAD. A final newline ends the last line, it
 * does not start an empty one. The registry's output budget cuts long files and lines.
 */
public final class SourceHandler implements ToolHandler {
    /** Largest blob the tool reads, 2 MiB. */
    public static final int MAX_BLOB_BYTES = Blobs.MAX_BYTES;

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

        Optional<ToolResult> pathError = PathValidator.validatePath(pathStr);
        if (pathError.isPresent()) {
            return pathError.get();
        }

        Side side;
        try {
            side = Side.valueOf(sideStr);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("invalid_side", "Side must be BASE or HEAD");
        }

        CommitSha commit = side == Side.BASE ? scope.base() : scope.head();
        RepoPath path = RepoPath.of(pathStr);

        byte[] content;
        switch (Blobs.read(git, commit, path, MAX_BLOB_BYTES)) {
            case Blobs.Blob.Missing m -> {
                return ToolResult.error("not_found", "File not found: " + path + " at " + sideStr);
            }
            case Blobs.Blob.TooLarge t -> {
                // Larger files are generated or binary in practice, and would cost memory and context for nothing
                return ToolResult.error(
                        "too_large", "File is " + t.bytes() + " bytes, over the " + MAX_BLOB_BYTES + " byte limit");
            }
            case Blobs.Blob.Content c -> content = c.bytes();
        }

        List<String> allLines = lines(new String(content, StandardCharsets.UTF_8));
        int count = allLines.size();

        int from = args.has("from") ? args.get("from").asInt() : 1;
        int to = args.has("to") ? args.get("to").asInt() : Integer.MAX_VALUE;

        if (from < 1 || to < 1 || from > to) {
            return ToolResult.error("invalid_range", "Invalid line range: from=" + from + " to=" + to);
        }
        if (args.has("from") && from > count) {
            return ToolResult.error(
                    "invalid_range",
                    "from=" + from + " is past the end of " + path + " at " + sideStr + ", which has " + count
                            + (count == 1 ? " line" : " lines"));
        }
        to = Math.min(to, count);

        ObjectNode result = mapper.createObjectNode();
        result.put("path", pathStr);
        result.put("side", sideStr);
        result.put("commit", commit.hex());

        ArrayNode lines = result.putArray("lines");
        for (int i = from - 1; i < to; i++) {
            ObjectNode lineNode = lines.addObject();
            lineNode.put("n", i + 1);
            lineNode.put("text", allLines.get(i));
        }
        return ToolResult.success(result);
    }

    /** The file's lines. An empty file has none, and a final newline does not add an empty line. */
    static List<String> lines(String text) {
        if (text.isEmpty()) {
            return List.of();
        }
        String[] parts = text.split("\n", -1);
        int count = text.endsWith("\n") ? parts.length - 1 : parts.length;
        return List.of(Arrays.copyOf(parts, count));
    }
}
