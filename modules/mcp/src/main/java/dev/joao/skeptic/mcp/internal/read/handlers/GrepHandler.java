package dev.joao.skeptic.mcp.internal.read.handlers;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepFailedException;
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
 * Handler for the grep tool. Runs git grep at BASE or HEAD. The pattern goes to git as given, and git is the judge
 * of it: a pattern or glob git refuses is {@code invalid_pattern} or {@code invalid_glob} with git's own reason, and a
 * search that could not run is {@code unavailable}, never an empty list that reads as "no matches" (wave 3 review,
 * F3-1).
 */
public final class GrepHandler implements ToolHandler {
    private static final System.Logger LOG = System.getLogger(GrepHandler.class.getName());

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
        List<GrepMatch> matches;
        try {
            matches = git.grep(commit, pattern, pathGlob, MAX_MATCHES + 1);
        } catch (GrepFailedException e) {
            return failure(e);
        } catch (InfrastructureException e) {
            // a timeout or unreadable output: what it found so far may not be the first matches
            LOG.log(System.Logger.Level.WARNING, "grep did not finish", e);
            return ToolResult.error(
                    "unavailable",
                    "The search did not complete, so this is not an empty result. Narrow it with pathGlob or a more"
                            + " specific pattern, or try again");
        }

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

    private static ToolResult failure(GrepFailedException e) {
        return switch (e.reason()) {
            case INVALID_PATTERN ->
                ToolResult.error(
                        "invalid_pattern",
                        "git grep -E refused the pattern: " + e.detail()
                                + ". It is a POSIX extended regular expression: escape a literal character with a"
                                + " backslash, e.g. \\( or \\*");
            case INVALID_GLOB ->
                ToolResult.error(
                        "invalid_glob",
                        "git refused the path glob: " + e.detail() + ". Use a plain glob such as src/**/*.java");
            case FAILED -> {
                LOG.log(System.Logger.Level.WARNING, "grep failed", e);
                yield ToolResult.error(
                        "unavailable",
                        "The search could not run on Skeptic's side. This is not an empty result: try again, or use"
                                + " source and history meanwhile");
            }
        };
    }
}
