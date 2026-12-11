package dev.joao.skeptic.analyse.internal.signals;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The {@code catch} clauses of lexed Java source, found by a linear scan of its code. */
final class CatchClauses {
    private static final Pattern ANNOTATION = Pattern.compile("@\\s*[\\w$.]+(\\s*\\([^)]*\\))?");
    private static final Pattern FINAL = Pattern.compile("\\bfinal\\b");
    private static final Pattern TRAILING_NAME = Pattern.compile("\\s+[\\w$]+\\s*$");
    private static final Pattern SPACE = Pattern.compile("\\s+");

    /** A catch parameter longer than this is not read: no real one is. */
    private static final int MAX_PARAMETER = 512;

    /**
     * One {@code catch} clause. Lines are 1-based lines of the lexed text.
     *
     * @param line the line of the {@code catch} keyword
     * @param paramsEndLine the line of the parameter's closing parenthesis
     * @param types the caught types as written, such as {@code Exception} or {@code java.io.IOException}
     * @param endLine the line of the block's closing brace
     * @param empty true when the block holds no code
     * @param commentOnly true when the block holds no code but a comment
     */
    record CatchClause(
            int line, int paramsEndLine, List<String> types, int endLine, boolean empty, boolean commentOnly) {
        CatchClause {
            types = List.copyOf(types);
        }
    }

    private CatchClauses() {}

    static List<CatchClause> in(JavaText text) {
        List<CatchClause> out = new ArrayList<>();
        int n = text.length();
        for (int i = 0; i + 5 <= n; i++) {
            if (!isCatchAt(text, i)) {
                continue;
            }
            int open = text.skipSpace(i + 5, n);
            if (open >= n || text.code(open) != '(' || text.matching(open) < 0) {
                continue;
            }
            int close = text.matching(open);
            int brace = text.skipSpace(close + 1, n);
            if (brace >= n || text.code(brace) != '{' || text.matching(brace) < 0) {
                continue;
            }
            int end = text.matching(brace);
            boolean empty = true;
            boolean comment = false;
            for (int k = brace + 1; k < end; k++) {
                if (!Character.isWhitespace(text.code(k))) {
                    empty = false;
                    break;
                }
                comment |= text.inComment(k);
            }
            out.add(new CatchClause(
                    text.lineOf(i),
                    text.lineOf(close),
                    close - open > MAX_PARAMETER ? List.of() : types(text.code(open + 1, close)),
                    text.lineOf(end),
                    empty,
                    comment));
            i += 4;
        }
        return out;
    }

    private static boolean isCatchAt(JavaText text, int i) {
        if (text.code(i) != 'c'
                || text.code(i + 1) != 'a'
                || text.code(i + 2) != 't'
                || text.code(i + 3) != 'c'
                || text.code(i + 4) != 'h') {
            return false;
        }
        boolean before = i == 0 || !JavaText.isWord(text.code(i - 1));
        boolean after = i + 5 == text.length() || !JavaText.isWord(text.code(i + 5));
        return before && after;
    }

    /** The types of a catch parameter such as {@code final IOException | RuntimeException e}. */
    static List<String> types(String parameter) {
        String p = FINAL.matcher(ANNOTATION.matcher(parameter).replaceAll(" ")).replaceAll(" ");
        p = TRAILING_NAME.matcher(p).replaceFirst("");
        List<String> out = new ArrayList<>();
        for (String type : p.split("\\|", -1)) {
            String t = SPACE.matcher(type).replaceAll("");
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }
}
