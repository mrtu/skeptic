package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.Hunk;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/** A plain LCS line diff for the fakes. Quadratic, which is fine for fixture-sized files. */
final class LineDiff {
    private LineDiff() {}

    record Lines(List<String> lines, boolean missingFinalNewline) {
        static Lines of(String content) {
            if (content.isEmpty()) {
                return new Lines(List.of(), false);
            }
            boolean missing = !content.endsWith("\n");
            String body = missing ? content : content.substring(0, content.length() - 1);
            return new Lines(List.of(body.split("\n", -1)), missing);
        }
    }

    /** For each base line (0-based), the head line it is kept as, or -1 when removed. */
    static int[] keptLines(List<String> a, List<String> b) {
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        int[] map = new int[a.size()];
        java.util.Arrays.fill(map, -1);
        int i = 0;
        int j = 0;
        while (i < a.size() && j < b.size()) {
            if (a.get(i).equals(b.get(j))) {
                map[i++] = j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                i++;
            } else {
                j++;
            }
        }
        return map;
    }

    static int commonLines(List<String> a, List<String> b) {
        int n = 0;
        for (int m : keptLines(a, b)) {
            if (m >= 0) {
                n++;
            }
        }
        return n;
    }

    /** Unified diff hunks with {@code context} lines of context. */
    static List<Hunk> hunks(String base, String head, int context) {
        Lines a = Lines.of(base);
        Lines b = Lines.of(head);
        List<String> al = new ArrayList<>(a.lines());
        List<String> bl = new ArrayList<>(b.lines());
        // A changed final newline makes the last line differ, as in git
        if (a.missingFinalNewline() != b.missingFinalNewline() && !al.isEmpty() && !bl.isEmpty()) {
            al.set(al.size() - 1, al.getLast() + (a.missingFinalNewline() ? "\0nonl" : ""));
            bl.set(bl.size() - 1, bl.getLast() + (b.missingFinalNewline() ? "\0nonl" : ""));
        }
        int[] kept = keptLines(al, bl);
        List<DiffLine> script = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < al.size() || j < bl.size()) {
            if (i < al.size() && kept[i] == j) {
                script.add(DiffLine.context(i + 1, j + 1, a.lines().get(i)));
                i++;
                j++;
            } else if (i < al.size() && kept[i] < 0) {
                script.add(
                        line(DiffLine.removed(i + 1, a.lines().get(i)), i == al.size() - 1 && a.missingFinalNewline()));
                i++;
            } else {
                script.add(
                        line(DiffLine.added(j + 1, b.lines().get(j)), j == bl.size() - 1 && b.missingFinalNewline()));
                j++;
            }
        }
        // mark the final context line too when neither side ends with a newline
        if (!script.isEmpty() && a.missingFinalNewline() && b.missingFinalNewline()) {
            DiffLine last = script.getLast();
            if (last.kind() == DiffLine.Kind.CONTEXT) {
                script.set(script.size() - 1, line(last, true));
            }
        }
        return group(script, context);
    }

    private static DiffLine line(DiffLine l, boolean noNewline) {
        return new DiffLine(l.kind(), l.baseLine(), l.headLine(), l.text(), noNewline);
    }

    private static List<Hunk> group(List<DiffLine> script, int context) {
        List<Hunk> hunks = new ArrayList<>();
        int n = script.size();
        int k = 0;
        while (k < n) {
            if (script.get(k).kind() == DiffLine.Kind.CONTEXT) {
                k++;
                continue;
            }
            int start = Math.max(0, k - context);
            int end = k;
            // extend while the next change is within 2 * context lines
            while (true) {
                int next = end + 1;
                while (next < n && script.get(next).kind() == DiffLine.Kind.CONTEXT) {
                    next++;
                }
                if (next < n && next - end - 1 <= 2 * context) {
                    end = next;
                } else {
                    break;
                }
            }
            int stop = Math.min(n, end + context + 1);
            hunks.add(hunk(script.subList(start, stop), script, start));
            k = stop;
        }
        return hunks;
    }

    private static Hunk hunk(List<DiffLine> lines, List<DiffLine> script, int offset) {
        int baseCount = (int)
                lines.stream().filter(l -> l.kind() != DiffLine.Kind.ADDED).count();
        int headCount = (int)
                lines.stream().filter(l -> l.kind() != DiffLine.Kind.REMOVED).count();
        int baseStart = firstOr(lines, true, script, offset);
        int headStart = firstOr(lines, false, script, offset);
        return new Hunk(baseStart, baseCount, headStart, headCount, lines);
    }

    /** The first line number on a side, or, for an empty side, the line before the hunk (0 at file start). */
    private static int firstOr(List<DiffLine> lines, boolean base, List<DiffLine> script, int offset) {
        for (DiffLine l : lines) {
            OptionalInt n = base ? l.baseLine() : l.headLine();
            if (n.isPresent()) {
                return n.getAsInt();
            }
        }
        for (int k = offset - 1; k >= 0; k--) {
            OptionalInt n = base ? script.get(k).baseLine() : script.get(k).headLine();
            if (n.isPresent()) {
                return n.getAsInt();
            }
        }
        return 0;
    }
}
