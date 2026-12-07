package dev.joao.skeptic.git.internal.diff;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Parses {@code git diff} output (with {@code a/} and {@code b/} prefixes) into a {@link PrDiff}.
 *
 * <p>Paths come from the unambiguous lines first: {@code rename from/to} and {@code copy from/to}, then
 * {@code ---}/{@code +++}. Only an entry with neither (a mode change, an empty file, a binary file) falls back
 * to the {@code diff --git} header, whose halves are equal for anything but a rename or copy. Quoted paths are
 * C-unquoted fully, octal escapes being UTF-8 bytes. Hunk lines are read by the counts in their header, so a
 * truncated or malformed diff is an {@link IllegalStateException}, never a silent misparse. Deleted files keep
 * their removed lines as one hunk, as git prints them.
 */
final class UnifiedDiffParser {
    private UnifiedDiffParser() {}

    private static final String DIFF_GIT = "diff --git ";
    private static final Pattern INDEX_LINE = Pattern.compile("^index [0-9a-f]+\\.\\.[0-9a-f]+(?: ([0-7]+))?$");
    private static final Pattern MODE = Pattern.compile("[0-7]{6}");
    private static final Pattern SIMILARITY = Pattern.compile("^similarity index (\\d+)%$");
    private static final Pattern HUNK_HEADER = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@");

    static PrDiff parse(CommitSha from, CommitSha to, String diffText) {
        String[] lines = diffText.split("\n", -1);
        List<FileDiff> files = new ArrayList<>();
        int i = 0;
        while (i < lines.length) {
            if (lines[i].startsWith(DIFF_GIT)) {
                i = parseFile(lines, i, files);
            } else if (lines[i].isEmpty()) {
                i++;
            } else {
                throw new IllegalStateException("unexpected line " + (i + 1) + " outside a file: " + lines[i]);
            }
        }
        files.sort(Comparator.comparing(FileDiff::path));
        return new PrDiff(from, to, files);
    }

    /** The paths and flags gathered from a file's extended header lines. */
    private static final class Header {
        ChangeType change = ChangeType.MODIFIED;

        @Nullable
        String baseMode;

        @Nullable
        String headMode;

        int similarity;
        boolean binary;

        @Nullable
        String fromLine;

        @Nullable
        String toLine;
        /** Whether the {@code ---} and {@code +++} lines were present. */
        boolean minusSeen;

        boolean plusSeen;
        /** From {@code ---}/{@code +++}: empty for {@code /dev/null} or when the line is absent. */
        Optional<String> minus = Optional.empty();

        Optional<String> plus = Optional.empty();
    }

    private static int parseFile(String[] lines, int start, List<FileDiff> out) {
        String headerText = lines[start].substring(DIFF_GIT.length());
        Header h = new Header();
        int i = start + 1;
        while (i < lines.length && !lines[i].startsWith(DIFF_GIT) && !lines[i].startsWith("@@")) {
            String line = lines[i];
            if (line.isEmpty()) {
                break;
            }
            readHeaderLine(line, h);
            i++;
        }

        String[] header = splitHeader(headerText, h);
        String basePath = h.fromLine != null ? h.fromLine : h.minus.orElse(header[0]);
        String headPath = h.toLine != null ? h.toLine : h.plus.orElse(header[1]);

        List<Hunk> hunks = new ArrayList<>();
        while (i < lines.length && lines[i].startsWith("@@")) {
            i = parseHunk(lines, i, hunks);
        }
        if (h.binary && !hunks.isEmpty()) {
            throw new IllegalStateException("binary file with hunks: " + headPath);
        }

        boolean added = h.change == ChangeType.ADDED;
        boolean deleted = h.change == ChangeType.DELETED;
        out.add(new FileDiff(
                h.change,
                added ? Optional.empty() : Optional.of(RepoPath.of(basePath)),
                deleted ? Optional.empty() : Optional.of(RepoPath.of(headPath)),
                added ? Optional.empty() : Optional.ofNullable(h.baseMode),
                deleted ? Optional.empty() : Optional.ofNullable(h.headMode),
                h.similarity,
                h.binary,
                hunks));
        return i;
    }

    private static void readHeaderLine(String line, Header h) {
        if (line.startsWith("new file mode ")) {
            h.change = ChangeType.ADDED;
            h.headMode = mode(line.substring("new file mode ".length()));
        } else if (line.startsWith("deleted file mode ")) {
            h.change = ChangeType.DELETED;
            h.baseMode = mode(line.substring("deleted file mode ".length()));
        } else if (line.startsWith("old mode ")) {
            h.baseMode = mode(line.substring("old mode ".length()));
        } else if (line.startsWith("new mode ")) {
            h.headMode = mode(line.substring("new mode ".length()));
        } else if (line.startsWith("rename from ")) {
            h.fromLine = unquote(line.substring("rename from ".length()));
        } else if (line.startsWith("rename to ")) {
            h.toLine = unquote(line.substring("rename to ".length()));
            h.change = ChangeType.RENAMED;
        } else if (line.startsWith("copy from ")) {
            h.fromLine = unquote(line.substring("copy from ".length()));
        } else if (line.startsWith("copy to ")) {
            h.toLine = unquote(line.substring("copy to ".length()));
            h.change = ChangeType.COPIED;
        } else if (line.startsWith("similarity index ")) {
            Matcher m = SIMILARITY.matcher(line);
            if (m.matches()) {
                h.similarity = Integer.parseInt(m.group(1));
            }
        } else if (line.startsWith("index ")) {
            Matcher m = INDEX_LINE.matcher(line);
            if (m.matches() && m.group(1) != null && h.baseMode == null && h.headMode == null) {
                h.baseMode = mode(m.group(1));
                h.headMode = h.baseMode;
            }
        } else if (line.startsWith("Binary files ") && line.endsWith(" differ")) {
            h.binary = true;
        } else if (line.startsWith("--- ")) {
            h.minus = sidePath(line.substring(4), "a/");
            h.minusSeen = true;
        } else if (line.startsWith("+++ ")) {
            h.plus = sidePath(line.substring(4), "b/");
            h.plusSeen = true;
        }
        // dissimilarity index and anything newer git adds carry nothing we keep
    }

    private static String mode(String text) {
        if (!MODE.matcher(text).matches()) {
            throw new IllegalStateException("bad file mode: " + text);
        }
        return text;
    }

    /**
     * The path on a {@code ---} or {@code +++} line: {@code /dev/null}, a quoted path, or a plain one. Git adds a
     * tab after a plain path that contains a space, so that one trailing tab is not part of the name (a name that
     * really ends in a tab is quoted).
     */
    private static Optional<String> sidePath(String text, String prefix) {
        if (text.equals("/dev/null")) {
            return Optional.empty();
        }
        String path;
        if (text.startsWith("\"")) {
            Unquoted u = unquoteAt(text, 0);
            if (u.end != text.length()) {
                throw new IllegalStateException("text after quoted path: " + text);
            }
            path = u.value;
        } else {
            path = text.endsWith("\t") ? text.substring(0, text.length() - 1) : text;
        }
        return Optional.of(stripPrefix(path, prefix));
    }

    /**
     * Splits {@code a/X b/Y} from the {@code diff --git} line. A quoted half is delimited by its quotes. Two plain
     * halves are split only when they are the same path, which holds for everything but renames and copies, whose
     * paths come from their own lines. When the split is ambiguous and nothing else gives the paths, it is an
     * error rather than a guess.
     */
    private static String[] splitHeader(String text, Header h) {
        boolean pathsKnown = (h.fromLine != null && h.toLine != null) || (h.minusSeen && h.plusSeen);
        if (text.startsWith("\"")) {
            Unquoted a = unquoteAt(text, 0);
            if (a.end >= text.length() || text.charAt(a.end) != ' ') {
                throw new IllegalStateException("bad diff header: " + text);
            }
            return new String[] {stripPrefix(a.value, "a/"), headerSecond(text.substring(a.end + 1))};
        }
        int quote = text.indexOf(" \"b/");
        if (quote >= 0 && text.endsWith("\"")) {
            return new String[] {stripPrefix(text.substring(0, quote), "a/"), headerSecond(text.substring(quote + 1))};
        }
        // a/P b/P has length 2 * |P| + 5
        int n = (text.length() - 5) / 2;
        if (text.length() > 5 && (text.length() - 5) % 2 == 0) {
            String first = text.substring(0, n + 2);
            String second = text.substring(n + 3);
            if (first.startsWith("a/")
                    && second.startsWith("b/")
                    && text.charAt(n + 2) == ' '
                    && first.substring(2).equals(second.substring(2))) {
                return new String[] {first.substring(2), second.substring(2)};
            }
        }
        if (pathsKnown) {
            // a rename or copy, or an edit with --- and +++ lines: the header is not needed
            return new String[] {"", ""};
        }
        throw new IllegalStateException("ambiguous diff header: " + text);
    }

    private static String headerSecond(String text) {
        if (text.startsWith("\"")) {
            Unquoted b = unquoteAt(text, 0);
            if (b.end != text.length()) {
                throw new IllegalStateException("text after quoted path: " + text);
            }
            return stripPrefix(b.value, "b/");
        }
        return stripPrefix(text, "b/");
    }

    private static String stripPrefix(String path, String prefix) {
        if (!path.startsWith(prefix)) {
            throw new IllegalStateException("path without " + prefix + " prefix: " + path);
        }
        return path.substring(prefix.length());
    }

    /** Reads one hunk by the counts in its header and returns the index of the line after it. */
    private static int parseHunk(String[] lines, int start, List<Hunk> out) {
        Matcher m = HUNK_HEADER.matcher(lines[start]);
        if (!m.find()) {
            throw new IllegalStateException("bad hunk header at line " + (start + 1) + ": " + lines[start]);
        }
        int baseStart = Integer.parseInt(m.group(1));
        int baseCount = m.group(2) != null ? Integer.parseInt(m.group(2)) : 1;
        int headStart = Integer.parseInt(m.group(3));
        int headCount = m.group(4) != null ? Integer.parseInt(m.group(4)) : 1;

        List<DiffLine> diffLines = new ArrayList<>();
        int baseLeft = baseCount;
        int headLeft = headCount;
        int baseLine = baseStart;
        int headLine = headStart;
        int i = start + 1;
        while (baseLeft > 0 || headLeft > 0) {
            if (i >= lines.length) {
                throw new IllegalStateException("diff ends inside the hunk at line " + (start + 1));
            }
            String line = lines[i];
            // an empty line is an empty context line, as git prints it with diff.suppressBlankEmpty
            char prefix = line.isEmpty() ? ' ' : line.charAt(0);
            String text = line.isEmpty() ? "" : line.substring(1);
            if (prefix == ' ' && baseLeft > 0 && headLeft > 0) {
                diffLines.add(DiffLine.context(baseLine++, headLine++, text));
                baseLeft--;
                headLeft--;
            } else if (prefix == '-' && baseLeft > 0) {
                diffLines.add(DiffLine.removed(baseLine++, text));
                baseLeft--;
            } else if (prefix == '+' && headLeft > 0) {
                diffLines.add(DiffLine.added(headLine++, text));
                headLeft--;
            } else if (prefix == '\\' && !diffLines.isEmpty()) {
                markNoNewline(diffLines);
            } else {
                throw new IllegalStateException("bad hunk line " + (i + 1) + ": " + line);
            }
            i++;
        }
        // "\ No newline at end of file" may follow the hunk's last line
        if (i < lines.length && lines[i].startsWith("\\") && !diffLines.isEmpty()) {
            markNoNewline(diffLines);
            i++;
        }
        out.add(new Hunk(baseStart, baseCount, headStart, headCount, diffLines));
        return i;
    }

    private static void markNoNewline(List<DiffLine> lines) {
        DiffLine last = lines.getLast();
        lines.set(lines.size() - 1, new DiffLine(last.kind(), last.baseLine(), last.headLine(), last.text(), true));
    }

    private record Unquoted(String value, int end) {}

    /** Decodes a C-quoted path, or returns a plain one as it is. */
    static String unquote(String text) {
        if (!text.startsWith("\"")) {
            return text;
        }
        Unquoted u = unquoteAt(text, 0);
        if (u.end != text.length()) {
            throw new IllegalStateException("text after quoted path: " + text);
        }
        return u.value;
    }

    /**
     * Decodes the quoted string starting at {@code start} (which is a {@code "}) as git's {@code quote_c_style}
     * writes it: {@code \a \b \t \n \v \f \r \" \\} and three-digit octal bytes. The bytes, octal or literal, are
     * collected first and decoded as UTF-8 at the end, so multi-byte characters come out whole.
     */
    private static Unquoted unquoteAt(String text, int start) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"') {
                return new Unquoted(bytes.toString(StandardCharsets.UTF_8), i + 1);
            }
            if (c != '\\') {
                int cp = text.codePointAt(i);
                bytes.writeBytes(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8));
                i += Character.charCount(cp);
                continue;
            }
            if (i + 1 >= text.length()) {
                break;
            }
            char e = text.charAt(i + 1);
            int simple = switch (e) {
                case 'a' -> 7;
                case 'b' -> '\b';
                case 't' -> '\t';
                case 'n' -> '\n';
                case 'v' -> 11;
                case 'f' -> '\f';
                case 'r' -> '\r';
                case '"' -> '"';
                case '\\' -> '\\';
                default -> -1;
            };
            if (simple >= 0) {
                bytes.write(simple);
                i += 2;
            } else if (i + 3 < text.length()
                    && isOctal(e)
                    && isOctal(text.charAt(i + 2))
                    && isOctal(text.charAt(i + 3))) {
                bytes.write(Integer.parseInt(text.substring(i + 1, i + 4), 8));
                i += 4;
            } else {
                throw new IllegalStateException("bad escape in quoted path: " + text);
            }
        }
        throw new IllegalStateException("unterminated quoted path: " + text);
    }

    private static boolean isOctal(char c) {
        return c >= '0' && c <= '7';
    }
}
