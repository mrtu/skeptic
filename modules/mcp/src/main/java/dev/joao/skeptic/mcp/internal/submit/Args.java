package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import java.util.Optional;
import java.util.OptionalInt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads tool arguments defensively and renders untrusted text inside error messages. The registry has
 * already checked the schema, but a handler never trusts that: a missing or mistyped value reads as absent.
 */
final class Args {
    /** Longest snippet of untrusted text echoed in an error message, in code points. */
    static final int SNIPPET = 160;

    private static final ObjectMapper JSON = new ObjectMapper();

    private Args() {}

    /** The string at {@code field}, empty when missing or not a string. */
    static Optional<String> string(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isString() ? Optional.of(v.stringValue()) : Optional.empty();
    }

    /** The string at {@code field}, or the empty string. Used only after the schema made the field required. */
    static String required(JsonNode node, String field) {
        return string(node, field).orElse("");
    }

    /**
     * The line number at {@code field}. Empty when the field is absent. A present value that is not a
     * whole number from 1 to {@link Integer#MAX_VALUE} gives an empty {@code OptionalInt}, for the caller to report.
     */
    static Optional<OptionalInt> line(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return Optional.empty();
        }
        if (!v.isNumber()) {
            return Optional.of(OptionalInt.empty());
        }
        try {
            int n = v.decimalValue().intValueExact();
            return Optional.of(n >= 1 ? OptionalInt.of(n) : OptionalInt.empty());
        } catch (ArithmeticException e) {
            return Optional.of(OptionalInt.empty());
        }
    }

    /** The raw text of a number, for error messages. */
    static String raw(JsonNode node, String field) {
        return node.path(field).toString();
    }

    /** A repository path, or the reason it is not one. */
    static PathOrError path(String text) {
        Optional<String> problem =
                PathValidator.validatePath(text).flatMap(r -> r.error()).map(e -> e.message());
        if (problem.isPresent()) {
            return new PathOrError(Optional.empty(), problem);
        }
        return new PathOrError(Optional.of(RepoPath.of(text)), Optional.empty());
    }

    record PathOrError(Optional<RepoPath> path, Optional<String> error) {}

    /** A symbol id, or empty when the text cannot be one. */
    static Optional<SymbolId> symbol(String text) {
        if (text.startsWith("-")) {
            return Optional.empty();
        }
        try {
            return Optional.of(SymbolId.of(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** A repository path as a JSON string literal, like {@link #quote(String)}. Paths come from the agent. */
    static String quote(RepoPath path) {
        return quote(path.value());
    }

    /**
     * Untrusted text as a JSON string literal, cut to {@link #SNIPPET} code points. Quotes, newlines and
     * control characters are escaped, so the text cannot change the shape of the message around it.
     */
    static String quote(String text) {
        String cut = text;
        if (text.codePointCount(0, text.length()) > SNIPPET) {
            cut = text.substring(0, text.offsetByCodePoints(0, SNIPPET)) + "…";
        }
        return JSON.writeValueAsString(cut);
    }
}
