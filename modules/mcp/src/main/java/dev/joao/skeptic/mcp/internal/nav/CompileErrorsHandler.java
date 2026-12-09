package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.code.CompileErrorSource.CompileError;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code compile_errors(path?)}: errors the index recorded at the review's head that are not at its merge-base.
 * An error is matched by file and message, not line, so code moving within a file does not make an old error new.
 * Both commits must be indexed: an error at head is new only against a base that was read. With a path, only that
 * file's errors are read at either commit, so the read limit never hides them behind other files' errors.
 */
public final class CompileErrorsHandler implements ToolHandler {
    /** Most errors read per commit. */
    static final int READ_LIMIT = 5_000;

    private final Optional<CompileErrorSource> source;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public CompileErrorsHandler(Optional<CompileErrorSource> source, CodeFacts facts, ObjectMapper mapper) {
        this.source = source;
        this.facts = facts;
        this.mapper = mapper;
    }

    private record Key(String path, String message) {}

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<String> path = Optional.empty();
        if (args.has("path")) {
            String text = args.path("path").asString("");
            Optional<ToolResult> pathError = PathValidator.validatePath(text);
            if (pathError.isPresent()) {
                return pathError.get();
            }
            path = Optional.of(text);
        }
        if (source.isEmpty()) {
            return ToolResult.error(
                    "not_available",
                    "Compile errors are not available in this Skeptic build yet. This is not an empty result: no"
                            + " errors were read");
        }
        for (Side side : Side.values()) {
            Optional<ToolResult> notReady = Nav.notReady(facts, Nav.at(scope, side));
            if (notReady.isPresent()) {
                return notReady.get();
            }
        }
        // One more than the limit, to know whether a list was cut. A path is read by path, so the limit applies to
        // that file's errors only, and matching by file and message is the same within one file
        Optional<RepoPath> only = path.map(RepoPath::of);
        List<CompileError> base = source.get().errors(scope.base(), only, READ_LIMIT + 1);
        List<CompileError> head = source.get().errors(scope.head(), only, READ_LIMIT + 1);
        boolean cut = base.size() > READ_LIMIT || head.size() > READ_LIMIT;

        Map<Key, Integer> atBase = new HashMap<>();
        for (CompileError error : base.subList(0, Math.min(READ_LIMIT, base.size()))) {
            atBase.merge(key(error), 1, Integer::sum);
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("base", scope.base().hex());
        result.put("head", scope.head().hex());
        path.ifPresent(p -> result.put("path", p));
        ArrayNode errors = result.putArray("errors");
        for (CompileError error : head.subList(0, Math.min(READ_LIMIT, head.size()))) {
            Key key = key(error);
            int left = atBase.getOrDefault(key, 0);
            if (left > 0) {
                atBase.put(key, left - 1);
                continue;
            }
            errors.addObject()
                    .put("path", error.path().value())
                    .put("line", Math.max(1, error.line()))
                    .put("message", error.message());
        }
        Nav.truncated(
                result,
                cut,
                "More than " + READ_LIMIT + " errors were recorded at a commit, so only the first were compared:"
                        + " the list is incomplete and may hold errors that are also at the merge-base.");
        if (errors.isEmpty() && !cut) {
            Nav.note(
                    result,
                    "No compile error at head that is not at the merge-base"
                            + path.map(p -> " in " + Nav.quote(p)).orElse("")
                            + ". The index runs without generated sources other than Immutables, so it is not a"
                            + " build.");
        }
        return ToolResult.success(result);
    }

    private static Key key(CompileError error) {
        return new Key(error.path().value(), error.message());
    }
}
