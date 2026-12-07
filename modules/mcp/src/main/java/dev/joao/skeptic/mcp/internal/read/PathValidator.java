package dev.joao.skeptic.mcp.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;

/**
 * Validates and normalizes paths from untrusted input.
 * Refuses path traversal attempts, absolute paths and option-like patterns.
 */
public final class PathValidator {
    private PathValidator() {}

    /**
     * Validates a path argument.
     *
     * @param path the path string from tool arguments
     * @return error if the path is invalid, empty if valid
     */
    public static Optional<ToolResult> validatePath(String path) {
        // Refuse empty paths
        if (path == null || path.isEmpty()) {
            return Optional.of(ToolResult.error("invalid_path", "Empty path"));
        }

        // Refuse absolute paths
        if (path.startsWith("/")) {
            return Optional.of(ToolResult.error("invalid_path", "Absolute paths not allowed"));
        }

        // Refuse option-like patterns (starts with -)
        if (path.startsWith("-")) {
            return Optional.of(ToolResult.error("invalid_path", "Option-like paths not allowed"));
        }

        // Refuse backslashes
        if (path.contains("\\")) {
            return Optional.of(ToolResult.error("invalid_path", "Backslashes not allowed in paths"));
        }

        // Refuse parent directory references
        if (path.contains("..")) {
            return Optional.of(ToolResult.error("invalid_path", "Parent directory references (..) not allowed"));
        }

        // Refuse NUL bytes
        if (path.indexOf('\0') >= 0) {
            return Optional.of(ToolResult.error("invalid_path", "NUL bytes not allowed"));
        }

        // Refuse control characters: git would need them quoted, and line-based git plumbing cannot carry them
        Optional<Integer> control =
                path.codePoints().filter(Character::isISOControl).boxed().findFirst();
        if (control.isPresent()) {
            return Optional.of(ToolResult.error(
                    "invalid_path",
                    String.format(
                            "Control character U+%04X not allowed in paths. Give the path as git prints it with"
                                    + " core.quotePath off, with no newline, tab or other control character",
                            control.get())));
        }

        // Try to construct a RepoPath - this will validate segment rules
        try {
            RepoPath.of(path);
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            // RepoPath's message echoes the path, which is untrusted: say what is wrong without it
            return Optional.of(ToolResult.error(
                    "invalid_path", "Empty or \".\" path segment not allowed, e.g. a//b, a/./b or a trailing /"));
        }
    }

    /**
     * Validates a glob pattern for grep.
     *
     * @param pattern the glob pattern
     * @return error if the pattern is invalid, empty if valid
     */
    public static Optional<ToolResult> validateGlob(String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            return Optional.empty(); // empty is OK - means all files
        }

        // Refuse option-like patterns
        if (pattern.startsWith("-")) {
            return Optional.of(ToolResult.error("invalid_glob", "Option-like patterns not allowed"));
        }

        // Refuse absolute paths
        if (pattern.startsWith("/")) {
            return Optional.of(ToolResult.error("invalid_glob", "Absolute paths not allowed in glob"));
        }

        // Refuse parent directory traversal
        if (pattern.contains("..")) {
            return Optional.of(
                    ToolResult.error("invalid_glob", "Parent directory references (..) not allowed in glob"));
        }

        return Optional.empty();
    }

    /**
     * Validates a grep pattern.
     *
     * @param pattern the regex pattern
     * @return error if the pattern is invalid, empty if valid
     */
    public static Optional<ToolResult> validateGrepPattern(String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            return Optional.of(ToolResult.error("invalid_pattern", "Empty pattern"));
        }

        // Refuse option-like patterns
        if (pattern.startsWith("-")) {
            return Optional.of(ToolResult.error("invalid_pattern", "Option-like patterns not allowed"));
        }

        // Refuse NUL bytes
        if (pattern.indexOf('\0') >= 0) {
            return Optional.of(ToolResult.error("invalid_pattern", "NUL bytes not allowed in pattern"));
        }

        return Optional.empty();
    }
}
