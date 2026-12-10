package dev.joao.skeptic.workflows.internal.trace;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Shows a path from a tool's input relative to the run: relative to {@code <run>/repo} for the repository, after
 * {@code (work) } for {@code <run>/work}, and {@code (outside the run)} for anything else, so no absolute path, home
 * directory or user name reaches the browser. Lexical only: {@code ..} is resolved, links are not followed, nothing
 * is read.
 *
 * @param repo {@code <run>/repo}, the agent's working directory, against which relative paths resolve. Empty while
 *     it is not known: a relative path is then shown normalised, and every absolute one is outside
 * @param work {@code <run>/work}, when known
 */
public record RunPaths(Optional<Path> repo, Optional<Path> work) {

    public static final String OUTSIDE = "(outside the run)";
    public static final String WORK_PREFIX = "(work) ";

    public RunPaths {
        repo = repo.map(p -> p.toAbsolutePath().normalize());
        work = work.map(p -> p.toAbsolutePath().normalize());
    }

    /** Before {@code system/init} said where the agent runs. */
    public static RunPaths unknown() {
        return new RunPaths(Optional.empty(), Optional.empty());
    }

    /**
     * From the working directory {@code system/init} reports: {@code <run>/repo}, with {@code <run>/work} beside it.
     * A directory with another name is taken as the repository alone.
     */
    public static RunPaths fromWorkingDirectory(String cwd) {
        Optional<Path> repo = parse(cwd).filter(Path::isAbsolute);
        Optional<Path> work = repo.filter(p ->
                        p.getFileName() != null && p.getFileName().toString().equals("repo") && p.getParent() != null)
                .map(p -> p.resolveSibling("work"));
        return new RunPaths(repo, work);
    }

    /** The path as shown. Its text is not cleaned here: the caller cleans and cuts it. */
    public String show(String raw) {
        Optional<Path> parsed = parse(raw);
        if (parsed.isEmpty()) {
            return OUTSIDE;
        }
        Path path = parsed.get();
        if (!path.isAbsolute()) {
            if (repo.isEmpty()) {
                Path normalised = path.normalize();
                return normalised.startsWith("..") ? OUTSIDE : display(normalised);
            }
            path = repo.get().resolve(path);
        }
        path = path.normalize();
        if (repo.isPresent() && path.startsWith(repo.get())) {
            return display(repo.get().relativize(path));
        }
        if (work.isPresent() && path.startsWith(work.get())) {
            return WORK_PREFIX + display(work.get().relativize(path));
        }
        return OUTSIDE;
    }

    private static String display(Path relative) {
        String text = relative.toString();
        return text.isEmpty() ? "." : text;
    }

    private static Optional<Path> parse(String raw) {
        if (raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Path.of(raw));
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }
}
