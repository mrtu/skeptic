package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * {@code todo-without-ticket}: an added comment holding a {@code TODO} or {@code FIXME} (the rules' {@code todoMarkers}
 * as whole words) whose comment line names no ticket (the rules' {@code ticketPattern}). Java-like files are lexed, so
 * a marker in a string is not a comment. Other files with a known comment syntax are read line by line. Diff only.
 */
public final class TodoWithoutTicketDetector implements SignalDetector {
    /** Extensions whose files have C-style comments, lexed like Java. */
    private static final Set<String> C_LIKE =
            Set.of("java", "kt", "kts", "scala", "groovy", "ts", "tsx", "js", "jsx", "mjs", "cjs", "go", "proto");

    /** Line comment markers by file extension or name, for files read line by line. */
    private static final Map<String, List<String>> LINE_MARKERS = Map.ofEntries(
            Map.entry("py", List.of("#")),
            Map.entry("sh", List.of("#")),
            Map.entry("bash", List.of("#")),
            Map.entry("yml", List.of("#")),
            Map.entry("yaml", List.of("#")),
            Map.entry("properties", List.of("#", "!")),
            Map.entry("bzl", List.of("#")),
            Map.entry("bazel", List.of("#")),
            Map.entry("BUILD", List.of("#")),
            Map.entry("conf", List.of("#", "//")),
            Map.entry("toml", List.of("#")),
            Map.entry("sql", List.of("--", "/*")),
            Map.entry("graphqls", List.of("#")),
            Map.entry("graphql", List.of("#")),
            Map.entry("xml", List.of("<!--")),
            Map.entry("html", List.of("<!--")),
            Map.entry("css", List.of("/*")),
            Map.entry("scss", List.of("//", "/*")));

    @Override
    public String kind() {
        return SignalKinds.TODO_WITHOUT_TICKET;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        Members members = new Members(context);
        for (FileDiff file : context.diff().files()) {
            Optional<RepoPath> head = file.headPath();
            if (head.isEmpty() || notes.full()) {
                continue;
            }
            HeadLines lines = HeadLines.of(file);
            if (lines.added().isEmpty()) {
                continue;
            }
            String extension = extension(head.get());
            if (C_LIKE.contains(extension)) {
                for (Chunks.Chunk chunk :
                        Chunks.of(sources, notes, context.head().commit(), head.get(), lines)) {
                    int first = chunk.firstLine();
                    for (int line : lines.added()
                            .subMap(first, first + chunk.text().lines())
                            .keySet()) {
                        String comment = chunk.text().commentOn(line - first + 1);
                        check(context, notes, members, head.get(), line, comment);
                    }
                }
            } else {
                List<String> markers = LINE_MARKERS.get(extension);
                if (markers == null) {
                    continue;
                }
                for (Map.Entry<Integer, String> added : lines.added().entrySet()) {
                    comment(added.getValue(), markers)
                            .ifPresent(c -> check(context, notes, members, head.get(), added.getKey(), c));
                }
            }
        }
        return notes.detection();
    }

    private void check(SignalContext context, Notes notes, Members members, RepoPath path, int line, String comment) {
        if (comment.isEmpty()) {
            return;
        }
        for (String marker : context.rules().todoMarkers()) {
            if (hasWord(comment, marker) && !context.rules().namesTicket(comment)) {
                notes.add(context.signal(
                        kind(),
                        members.around(path, line),
                        Optional.of(path),
                        OptionalInt.of(line),
                        marker + " without a ticket: " + Quote.of(comment.strip())));
                return;
            }
        }
    }

    /** The extension of a file, or its whole name when it has none, such as {@code BUILD}. */
    static String extension(RepoPath path) {
        String name = path.fileName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }

    /** The comment on a line, from the first line comment marker, if any. */
    static Optional<String> comment(String line, List<String> markers) {
        int first = -1;
        for (String marker : markers) {
            int at = line.indexOf(marker);
            if (at >= 0 && (first < 0 || at < first)) {
                first = at;
            }
        }
        return first < 0 ? Optional.empty() : Optional.of(line.substring(first));
    }

    /** True when {@code word} occurs in {@code text} with no letter, digit or underscore on either side. */
    static boolean hasWord(String text, String word) {
        int from = 0;
        while (true) {
            int at = text.indexOf(word, from);
            if (at < 0) {
                return false;
            }
            int end = at + word.length();
            boolean before = at == 0 || !isWordChar(text.charAt(at - 1));
            boolean after = end == text.length() || !isWordChar(text.charAt(end));
            if (before && after) {
                return true;
            }
            from = at + 1;
        }
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
