package dev.joao.skeptic.git.internal.diff;

import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses unified diff output from git diff into {@link PrDiff}.
 */
final class UnifiedDiffParser {
    private UnifiedDiffParser() {}

    private static final Pattern DIFF_HEADER =
            Pattern.compile("^diff --git (?:\"a/(.*)\"|a/(.*)) (?:\"b/(.*)\"|b/(.*))$");
    private static final Pattern INDEX_LINE = Pattern.compile("^index ([0-9a-f]+)\\.\\.([0-9a-f]+)( ([0-7]+))?$");
    private static final Pattern MODE_LINE = Pattern.compile("^(new|old|deleted) file mode ([0-7]+)$");
    private static final Pattern RENAME_FROM = Pattern.compile("^rename from (.+)$");
    private static final Pattern RENAME_TO = Pattern.compile("^rename to (.+)$");
    private static final Pattern COPY_FROM = Pattern.compile("^copy from (.+)$");
    private static final Pattern COPY_TO = Pattern.compile("^copy to (.+)$");
    private static final Pattern SIMILARITY = Pattern.compile("^similarity index (\\d+)%$");
    private static final Pattern HUNK_HEADER = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@");
    private static final Pattern BINARY_MARKER = Pattern.compile("^Binary files .* differ$");
    private static final String NO_NEWLINE_MARKER = "\\ No newline at end of file";

    static PrDiff parse(CommitSha mergeBase, CommitSha head, String diffText) {
        List<FileDiff> files = new ArrayList<>();
        String[] lines = diffText.split("\n", -1);

        int i = 0;
        while (i < lines.length) {
            if (lines[i].startsWith("diff --git ")) {
                ParsedFile file = parseFile(lines, i);
                files.add(file.diff);
                i = file.nextLine;
            } else {
                i++;
            }
        }

        files.sort(Comparator.comparing(FileDiff::path));
        return new PrDiff(mergeBase, head, files);
    }

    private record ParsedFile(FileDiff diff, int nextLine) {}

    private static ParsedFile parseFile(String[] lines, int start) {
        int i = start;

        // Parse diff --git header
        Matcher diffMatcher = DIFF_HEADER.matcher(lines[i]);
        if (!diffMatcher.matches()) {
            throw new IllegalStateException("expected diff header at line " + i);
        }

        // Groups: 1=quoted a, 2=unquoted a, 3=quoted b, 4=unquoted b
        String aPath = diffMatcher.group(1) != null ? unquotePath(diffMatcher.group(1)) : diffMatcher.group(2);
        String bPath = diffMatcher.group(3) != null ? unquotePath(diffMatcher.group(3)) : diffMatcher.group(4);
        i++;

        // Parse metadata
        ChangeType changeType = ChangeType.MODIFIED;
        String baseMode = null;
        String headMode = null;
        int similarity = 0;
        boolean binary = false;
        String renameFrom = null;
        String renameTo = null;

        // Look ahead for metadata lines
        while (i < lines.length && !lines[i].startsWith("diff --git ") && !lines[i].startsWith("@@")) {
            String line = lines[i];

            if (line.startsWith("new file mode ")) {
                Matcher m = MODE_LINE.matcher(line);
                if (m.matches()) {
                    changeType = ChangeType.ADDED;
                    headMode = m.group(2);
                }
                i++;
            } else if (line.startsWith("deleted file mode ")) {
                Matcher m = MODE_LINE.matcher(line);
                if (m.matches()) {
                    changeType = ChangeType.DELETED;
                    baseMode = m.group(2);
                }
                i++;
            } else if (line.startsWith("old mode ")) {
                baseMode = line.substring("old mode ".length());
                i++;
            } else if (line.startsWith("new mode ")) {
                headMode = line.substring("new mode ".length());
                i++;
            } else if (line.startsWith("rename from ")) {
                Matcher m = RENAME_FROM.matcher(line);
                if (m.matches()) {
                    renameFrom = unquotePath(m.group(1));
                }
                i++;
            } else if (line.startsWith("rename to ")) {
                Matcher m = RENAME_TO.matcher(line);
                if (m.matches()) {
                    renameTo = unquotePath(m.group(1));
                    changeType = ChangeType.RENAMED;
                }
                i++;
            } else if (line.startsWith("copy from ")) {
                Matcher m = COPY_FROM.matcher(line);
                if (m.matches()) {
                    renameFrom = unquotePath(m.group(1));
                }
                i++;
            } else if (line.startsWith("copy to ")) {
                Matcher m = COPY_TO.matcher(line);
                if (m.matches()) {
                    renameTo = unquotePath(m.group(1));
                    changeType = ChangeType.COPIED;
                }
                i++;
            } else if (line.startsWith("similarity index ")) {
                Matcher m = SIMILARITY.matcher(line);
                if (m.matches()) {
                    similarity = Integer.parseInt(m.group(1));
                }
                i++;
            } else if (line.startsWith("index ")) {
                Matcher m = INDEX_LINE.matcher(line);
                if (m.matches()) {
                    if (m.group(4) != null && baseMode == null && headMode == null) {
                        baseMode = m.group(4);
                        headMode = m.group(4);
                    }
                }
                i++;
            } else if (line.startsWith("Binary files ")
                    || BINARY_MARKER.matcher(line).matches()) {
                binary = true;
                i++;
            } else if (line.startsWith("--- ") || line.startsWith("+++ ")) {
                i++;
            } else if (line.isEmpty()) {
                i++;
            } else {
                break;
            }
        }

        // Determine actual paths
        Optional<RepoPath> basePath;
        Optional<RepoPath> headPath;

        if (changeType == ChangeType.RENAMED || changeType == ChangeType.COPIED) {
            basePath = Optional.of(RepoPath.of(renameFrom != null ? renameFrom : aPath));
            headPath = Optional.of(RepoPath.of(renameTo != null ? renameTo : bPath));
        } else if (changeType == ChangeType.ADDED) {
            basePath = Optional.empty();
            headPath = Optional.of(RepoPath.of(bPath));
        } else if (changeType == ChangeType.DELETED) {
            basePath = Optional.of(RepoPath.of(aPath));
            headPath = Optional.empty();
        } else {
            basePath = Optional.of(RepoPath.of(aPath));
            headPath = Optional.of(RepoPath.of(bPath));
        }

        // Parse hunks if not binary and not deleted
        List<Hunk> hunks = new ArrayList<>();
        if (!binary && changeType != ChangeType.DELETED) {
            while (i < lines.length && lines[i].startsWith("@@")) {
                ParsedHunk hunk = parseHunk(lines, i);
                hunks.add(hunk.hunk);
                i = hunk.nextLine;
            }
        }

        FileDiff diff = new FileDiff(
                changeType,
                basePath,
                headPath,
                Optional.ofNullable(baseMode),
                Optional.ofNullable(headMode),
                similarity,
                binary,
                hunks);

        return new ParsedFile(diff, i);
    }

    private record ParsedHunk(Hunk hunk, int nextLine) {}

    private static ParsedHunk parseHunk(String[] lines, int start) {
        // Parse hunk header: @@ -1,5 +1,4 @@
        Matcher m = HUNK_HEADER.matcher(lines[start]);
        if (!m.find()) {
            throw new IllegalStateException("expected hunk header at line " + start);
        }

        int baseStart = Integer.parseInt(m.group(1));
        int baseCount = m.group(2) != null ? Integer.parseInt(m.group(2)) : 1;
        int headStart = Integer.parseInt(m.group(3));
        int headCount = m.group(4) != null ? Integer.parseInt(m.group(4)) : 1;

        List<DiffLine> diffLines = new ArrayList<>();
        int i = start + 1;
        int baseLine = baseStart;
        int headLine = headStart;

        while (i < lines.length) {
            String line = lines[i];

            if (line.startsWith("@@") || line.startsWith("diff --git ")) {
                break;
            }

            if (line.equals(NO_NEWLINE_MARKER)) {
                // Mark the previous line as having no newline
                if (!diffLines.isEmpty()) {
                    DiffLine last = diffLines.getLast();
                    diffLines.set(
                            diffLines.size() - 1,
                            new DiffLine(last.kind(), last.baseLine(), last.headLine(), last.text(), true));
                }
                i++;
                continue;
            }

            if (line.isEmpty()) {
                // Empty line means end of hunk or end of diff output
                break;
            }

            char prefix = line.charAt(0);
            String text = line.length() > 1 ? line.substring(1) : "";

            if (prefix == ' ') {
                diffLines.add(DiffLine.context(baseLine++, headLine++, text));
            } else if (prefix == '+') {
                diffLines.add(DiffLine.added(headLine++, text));
            } else if (prefix == '-') {
                diffLines.add(DiffLine.removed(baseLine++, text));
            } else if (prefix == '\\') {
                // Already handled above
                i++;
                continue;
            } else {
                // Unknown prefix - treat as context
                diffLines.add(DiffLine.context(baseLine++, headLine++, text));
            }

            i++;
        }

        Hunk hunk = new Hunk(baseStart, baseCount, headStart, headCount, diffLines);
        return new ParsedHunk(hunk, i);
    }

    /**
     * Unquotes a git path. Git quotes paths with special characters using C-style escaping,
     * prefixed and suffixed with double quotes.
     */
    private static String unquotePath(String path) {
        if (path.startsWith("\"") && path.endsWith("\"")) {
            String inner = path.substring(1, path.length() - 1);
            StringBuilder result = new StringBuilder();
            int i = 0;
            while (i < inner.length()) {
                if (inner.charAt(i) == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(i + 1);
                    if (next == 'n') {
                        result.append('\n');
                        i += 2;
                    } else if (next == 't') {
                        result.append('\t');
                        i += 2;
                    } else if (next == '\\') {
                        result.append('\\');
                        i += 2;
                    } else if (next == '"') {
                        result.append('"');
                        i += 2;
                    } else if (next >= '0' && next <= '7') {
                        // Octal escape sequence
                        int end = i + 2;
                        while (end < Math.min(i + 4, inner.length())
                                && inner.charAt(end) >= '0'
                                && inner.charAt(end) <= '7') {
                            end++;
                        }
                        int code = Integer.parseInt(inner.substring(i + 1, end), 8);
                        result.append((char) code);
                        i = end;
                    } else {
                        result.append(next);
                        i += 2;
                    }
                } else {
                    result.append(inner.charAt(i));
                    i++;
                }
            }
            return result.toString();
        }
        return path;
    }
}
