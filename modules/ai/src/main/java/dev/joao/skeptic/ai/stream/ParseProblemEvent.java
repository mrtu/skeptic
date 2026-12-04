package dev.joao.skeptic.ai.stream;

import java.util.Optional;
import org.jspecify.annotations.NullMarked;
import tools.jackson.databind.JsonNode;

/**
 * Event emitted when parsing encounters a problem.
 *
 * <p>Instead of throwing exceptions, the parser emits ParseProblemEvent for bad JSON, truncated
 * lines, or other parsing issues.
 */
@NullMarked
public record ParseProblemEvent(
        long offset, int length, String problem, Optional<String> line, Optional<Throwable> cause)
        implements StreamEvent {

    @Override
    public JsonNode rawJson() {
        // Parse problems have no valid JSON, so this is a missing node, never null
        return tools.jackson.databind.node.MissingNode.getInstance();
    }

    public ParseProblemEvent(long offset, int length, String problem, String line, Throwable cause) {
        this(offset, length, problem, Optional.of(line), Optional.of(cause));
    }

    public ParseProblemEvent(long offset, int length, String problem, String line) {
        this(offset, length, problem, Optional.of(line), Optional.empty());
    }

    public ParseProblemEvent(long offset, int length, String problem) {
        this(offset, length, problem, Optional.empty(), Optional.empty());
    }
}
