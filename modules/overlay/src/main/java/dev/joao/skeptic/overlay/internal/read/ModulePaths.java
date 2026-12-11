package dev.joao.skeptic.overlay.internal.read;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.Optional;

/**
 * Paths as a module's files write them, turned into repository paths. The overlay writes them relative to the module's
 * scope path, or relative to the repository with a leading {@code /} (the CLI's {@code findings.repo_path}).
 */
public final class ModulePaths {
    private ModulePaths() {}

    /**
     * A path as {@code index.json}, {@code surfaces.json} and {@code findings.json} evidence write it: {@code /x} is
     * {@code x}, anything else lies under the scope. Leading {@code ./} is dropped.
     *
     * @param scope the module's scope path, ending in {@code /}, or empty for the root module
     */
    public static Optional<RepoPath> resolve(String scope, String raw) {
        String s = withoutDotSlash(raw);
        return s.startsWith("/") ? repoPath(s.substring(1)) : repoPath(scope + s);
    }

    /**
     * A path written by hand, in a flag's note or a question's files: as {@link #resolve}, except that a path already
     * starting with the scope path is taken as repository-relative, as the CLI's {@code flow} and {@code finding}
     * commands strip it.
     */
    public static Optional<RepoPath> resolveLoose(String scope, String raw) {
        String s = withoutDotSlash(raw);
        if (!scope.isEmpty() && s.startsWith(scope)) {
            return repoPath(s);
        }
        return resolve(scope, s);
    }

    /**
     * A file or directory a question lists, as {@link #resolveLoose} resolves it, keeping a directory's trailing
     * {@code /}.
     */
    public static Optional<String> questionFile(String scope, String raw) {
        String s = withoutDotSlash(raw);
        boolean dir = s.endsWith("/");
        String bare = dir ? s.substring(0, s.length() - 1) : s;
        return resolveLoose(scope, bare).map(p -> dir ? p.value() + "/" : p.value());
    }

    /**
     * A module's scope path as {@code meta.json} {@code scope.path} writes it: {@code polymon/handlers} becomes
     * {@code polymon/handlers/}, and {@code .} or nothing the root's empty scope. Empty when it is not a relative path
     * inside the repository.
     */
    public static Optional<String> scope(String raw) {
        String s = withoutDotSlash(raw.strip());
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty() || s.equals(".")) {
            return Optional.of("");
        }
        return repoPath(s).map(p -> p.value() + "/");
    }

    private static String withoutDotSlash(String raw) {
        String s = raw;
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        return s;
    }

    private static Optional<RepoPath> repoPath(String s) {
        try {
            return Optional.of(RepoPath.of(s));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
