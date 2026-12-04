package dev.joao.skeptic.core.model;

/**
 * A repository-relative file path with forward slashes, as git prints it. Absolute paths, {@code ..}
 * segments, backslashes and empty segments are rejected, so a {@code RepoPath} can never escape the
 * repository it is resolved against.
 */
public record RepoPath(String value) implements Comparable<RepoPath> {
    public RepoPath {
        Checks.require(!value.isEmpty(), "empty path");
        Checks.require(!value.startsWith("/"), "absolute path: " + value);
        Checks.require(value.indexOf('\\') < 0, "backslash in path: " + value);
        Checks.require(value.indexOf('\0') < 0, "NUL in path");
        for (String segment : value.split("/", -1)) {
            Checks.require(!segment.isEmpty() && !segment.equals(".") && !segment.equals(".."), "bad path: " + value);
        }
    }

    public static RepoPath of(String value) {
        return new RepoPath(value);
    }

    /** The last path segment. */
    public String fileName() {
        return value.substring(value.lastIndexOf('/') + 1);
    }

    public boolean isJava() {
        return value.endsWith(".java");
    }

    @Override
    public int compareTo(RepoPath other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value;
    }
}
