package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handler for the grep tool. Runs git grep at BASE or HEAD.
 */
public final class GrepHandler implements ToolHandler {
    /** Most matches returned. The registry's output budget may return fewer. */
    public static final int MAX_MATCHES = 200;

    private final GitObjects git;
    private final ObjectMapper mapper;

    public GrepHandler(GitObjects git, ObjectMapper mapper) {
        this.git = git;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        String pattern = args.get("pattern").stringValue();
        String sideStr = args.has("side") ? args.get("side").stringValue() : "HEAD";
        String pathGlob = args.has("pathGlob") ? args.get("pathGlob").stringValue() : "**";

        // Validate pattern
        Optional<ToolResult> patternError = PathValidator.validateGrepPattern(pattern);
        if (patternError.isPresent()) {
            return patternError.get();
        }

        Optional<String> regexProblem = EreCheck.problem(pattern);
        if (regexProblem.isPresent()) {
            return ToolResult.error(
                    "invalid_pattern",
                    "The pattern is not a valid extended regular expression: " + regexProblem.get()
                            + ". Escape literal characters with a backslash, e.g. \\(");
        }

        // Validate glob
        Optional<ToolResult> globError = PathValidator.validateGlob(pathGlob);
        if (globError.isPresent()) {
            return globError.get();
        }

        // Validate side
        Side side;
        try {
            side = Side.valueOf(sideStr);
        } catch (IllegalArgumentException e) {
            return ToolResult.error("invalid_side", "Side must be BASE or HEAD");
        }

        CommitSha commit = side == Side.BASE ? scope.base() : scope.head();

        // Run grep with limit. One match over the limit tells whether there are more
        List<GrepMatch> matches = git.grep(commit, pattern, pathGlob, MAX_MATCHES + 1);

        boolean truncated = matches.size() > MAX_MATCHES;
        if (truncated) {
            matches = matches.subList(0, MAX_MATCHES);
        }

        ObjectNode result = mapper.createObjectNode();
        ArrayNode matchesArray = result.putArray("matches");

        for (GrepMatch match : matches) {
            ObjectNode matchNode = matchesArray.addObject();
            matchNode.put("path", match.path().value());
            matchNode.put("line", match.line());
            matchNode.put("text", match.text()); // Untrusted text as data field
        }

        result.put("truncated", truncated);

        return ToolResult.success(result);
    }
}
