package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.model.RepoPath;

/**
 * The repository-relative path prefix a graph export covers (GRF-3): a directory, a file, or the whole repository.
 * Symbols are those declared in files under it, edges those whose source is.
 *
 * @param path the prefix without leading {@code ./} or trailing {@code /}, empty for the whole repository
 */
public record ExportScope(String path) {
    /** The whole repository. */
    public static final ExportScope WHOLE = new ExportScope("");

    public ExportScope {
        if (!path.isEmpty()) {
            RepoPath.of(path);
        }
    }

    /**
     * A scope as a caller writes it: {@code ""} or {@code "."} for the whole repository, else a path with an optional
     * leading {@code ./} and trailing {@code /}. An absolute path, {@code ..}, an empty segment or a NUL is refused.
     *
     * @throws IllegalArgumentException for a path that is not repository-relative
     */
    public static ExportScope parse(String raw) {
        String path = raw;
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        while (path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.isEmpty() || path.equals(".")) {
            return WHOLE;
        }
        return new ExportScope(path);
    }

    /** True when {@code file} is the scope's file or lies under its directory. */
    public boolean covers(RepoPath file) {
        if (path.isEmpty()) {
            return true;
        }
        String value = file.value();
        return value.equals(path) || (value.startsWith(path) && value.charAt(path.length()) == '/');
    }

    @Override
    public String toString() {
        return path.isEmpty() ? "." : path;
    }
}
