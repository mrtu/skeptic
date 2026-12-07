package dev.joao.skeptic.core.model;

/**
 * A repository-relative file path with forward slashes, as git prints it. Absolute paths, NUL, and empty,
 * {@code .} or {@code ..} segments are rejected, so a {@code RepoPath} can never escape the repository it is
 * resolved against.
 *
 * <p>A backslash is an ordinary character (wave 3 review, F1-1). Git and GitHub accept it in a file name, and on
 * the POSIX systems Skeptic runs on it is never a separator, so {@code ..\x} is one segment named that and cannot
 * escape. Refusing it made a PR with such a file undiffable. Every path git can store is therefore a
 * {@code RepoPath}: git itself refuses the empty, {@code .} and {@code ..} names and the NUL this record rejects.
 */
public record RepoPath(String value) implements Comparable<RepoPath> {
    public RepoPath {
        Checks.require(!value.isEmpty(), "empty path");
        Checks.require(!value.startsWith("/"), "absolute path: " + value);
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
