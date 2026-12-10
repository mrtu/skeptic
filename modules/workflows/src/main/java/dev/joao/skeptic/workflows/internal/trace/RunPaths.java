package dev.joao.skeptic.workflows.internal.trace;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shows a path from a tool's input relative to the run: relative to {@code <run>/repo} for the repository, after
 * {@code (work) } for {@code <run>/work}, and {@code (outside the run)} for anything else (a path starting with
 * {@code ~} included), so no absolute path, home directory or user name reaches the browser through {@code file_path}
 * or {@code path}. Lexical only: {@code ..} is resolved, links are not followed, nothing is read.
 *
 * <p>Free text the agent writes elsewhere (a {@code Bash} command, a pattern, its own text) is only redacted, best
 * effort, by {@link #redact}: the repository, work and run directories and the home directory are replaced, and
 * credentials of the common shapes (an {@code Authorization} header, a bearer token, a {@code token=} or
 * {@code password=} value, GitHub, GitLab, Slack, AWS and API keys) are hidden (wave UXa review, UX4-4). A secret of
 * another shape can still show.
 *
 * @param repo {@code <run>/repo}, the agent's working directory, against which relative paths resolve. Empty while
 *     it is not known: a relative path is then shown normalised, and every absolute one is outside
 * @param work {@code <run>/work}, when known
 */
public record RunPaths(Optional<Path> repo, Optional<Path> work) {

    public static final String OUTSIDE = "(outside the run)";
    public static final String WORK_PREFIX = "(work) ";

    /** What a hidden credential shows as. */
    public static final String REDACTED = "[redacted]";

    /** The run directory, {@code <run>}, in free text. */
    public static final String RUN = "(run)";

    /** A credential after a name that says what it is: the name stays, the value goes. */
    private static final List<Pattern> NAMED_SECRETS = List.of(
            Pattern.compile("(?i)\\b((?:proxy-)?authorization\\s*:\\s*)[^'\"\\n]+"),
            Pattern.compile("(?i)\\b(bearer\\s+)[A-Za-z0-9._~+/=-]+"),
            Pattern.compile("(?i)((?:^|[\\s?&;'\"-])[A-Za-z0-9_]*(?:token|secret|password|passwd|api[_-]?key|apikey)"
                    + "[A-Za-z0-9_]*\\s*[=:]\\s*['\"]?)[^\\s&'\";]+"));

    /** A credential recognisable by its own shape. */
    private static final Pattern KEY_SECRETS = Pattern.compile("\\b(?:gh[pousr]_[A-Za-z0-9]{20,}"
            + "|github_pat_[A-Za-z0-9_]{20,}|xox[abprs]-[A-Za-z0-9-]{10,}|AKIA[0-9A-Z]{16}"
            + "|sk-[A-Za-z0-9_-]{20,}|glpat-[A-Za-z0-9_-]{20,})");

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

    /**
     * Free text with credentials of the common shapes, the run's directories and the home directory replaced (see the
     * class comment). Best effort: it does not parse shell or patterns.
     */
    public String redact(String text) {
        return redact(text, Optional.ofNullable(System.getProperty("user.home")).filter(h -> h.length() > 1));
    }

    String redact(String text, Optional<String> home) {
        String out = secrets(text);
        // The longest first, so the repository is not shown as the run's directory and "/repo"
        if (repo.isPresent()) {
            out = out.replace(repo.get().toString(), ".");
        }
        if (work.isPresent()) {
            out = out.replace(work.get().toString(), "(work)");
        }
        Optional<Path> run = work.map(Path::getParent);
        if (run.isPresent()) {
            out = out.replace(run.get().toString(), RUN);
        }
        if (home.isPresent()) {
            out = out.replace(home.get(), "~");
        }
        return out;
    }

    /** Free text with credentials of the common shapes hidden (see the class comment), and nothing else changed. */
    public static String secrets(String text) {
        String out = text;
        for (Pattern p : NAMED_SECRETS) {
            out = p.matcher(out).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + REDACTED));
        }
        return KEY_SECRETS.matcher(out).replaceAll(REDACTED);
    }

    /** The path as shown. Its text is not cleaned here: the caller cleans and cuts it. */
    public String show(String raw) {
        if (raw.strip().startsWith("~")) {
            // The shell reads it as the home directory, so it is never a path in the run
            return OUTSIDE;
        }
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
