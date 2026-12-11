package dev.joao.skeptic.analyse.internal.signals;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;

/**
 * Java source split into code and comments by one linear pass, for the lexical signals. {@link #code} is the text with
 * every comment and the contents of every string, character and text block literal blanked to spaces (line breaks
 * kept), so a search of it never matches inside a comment or a literal. {@link #matching} pairs the brackets of the
 * code in the same pass, so finding a block's end takes constant time.
 *
 * <p>The lexer knows nothing about the code's meaning: an unclosed comment or literal runs to the end of the text, and
 * an unbalanced bracket has no match.
 */
public final class JavaText {
    private final String text;
    private final char[] code;
    private final BitSet comment;
    private final int[] lineStarts;
    private final int[] match;

    private JavaText(String text) {
        this.text = text;
        this.code = text.toCharArray();
        this.comment = new BitSet(text.length());
        lex();
        this.lineStarts = lineStarts(text);
        this.match = brackets(code);
    }

    /** Lexes the text. Time and memory are linear in its length. */
    public static JavaText of(String text) {
        return new JavaText(text);
    }

    private void lex() {
        int n = text.length();
        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            char next = i + 1 < n ? text.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                int end = text.indexOf('\n', i);
                end = end < 0 ? n : end;
                blank(i, end, true);
                i = end;
            } else if (c == '/' && next == '*') {
                int close = text.indexOf("*/", i + 2);
                int end = close < 0 ? n : close + 2;
                blank(i, end, true);
                i = end;
            } else if (c == '"' && text.startsWith("\"\"\"", i)) {
                int j = i + 3;
                while (j < n && !text.startsWith("\"\"\"", j)) {
                    j += text.charAt(j) == '\\' ? 2 : 1;
                }
                j = Math.min(j, n);
                blank(i + 3, j, false);
                i = Math.min(j + 3, n);
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < n && text.charAt(j) != c && text.charAt(j) != '\n') {
                    j += text.charAt(j) == '\\' ? 2 : 1;
                }
                j = Math.min(j, n);
                blank(i + 1, j, false);
                i = j < n && text.charAt(j) == c ? j + 1 : j;
            } else {
                i++;
            }
        }
    }

    private void blank(int from, int to, boolean isComment) {
        for (int k = from; k < to; k++) {
            if (code[k] != '\n') {
                code[k] = ' ';
            }
        }
        if (isComment && to > from) {
            comment.set(from, to);
        }
    }

    private static int[] lineStarts(String text) {
        int count = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        int[] starts = new int[count];
        int line = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts[line++] = i + 1;
            }
        }
        return starts;
    }

    private static int[] brackets(char[] code) {
        int[] match = new int[code.length];
        Arrays.fill(match, -1);
        Deque<Integer> open = new ArrayDeque<>();
        for (int i = 0; i < code.length; i++) {
            char c = code[i];
            if (c == '(' || c == '{' || c == '[') {
                open.push(i);
            } else if (c == ')' || c == '}' || c == ']') {
                // An unbalanced closer is left unmatched; openers left above its partner are dropped
                char want = c == ')' ? '(' : c == '}' ? '{' : '[';
                while (!open.isEmpty() && code[open.peek()] != want && closes(code[open.peek()], c)) {
                    open.pop();
                }
                if (!open.isEmpty() && code[open.peek()] == want) {
                    int o = open.pop();
                    match[o] = i;
                    match[i] = o;
                }
            }
        }
        return match;
    }

    /** True when an opener left open can be dropped to reach a partner for a closer: a {@code ( [} inside braces. */
    private static boolean closes(char opener, char closer) {
        return closer == '}' && opener != '{';
    }

    /** The source as given. */
    public String text() {
        return text;
    }

    /** The length of the source. */
    public int length() {
        return code.length;
    }

    /** The code character at an offset: comments and literal contents read as spaces. */
    public char code(int offset) {
        return code[offset];
    }

    /** The code between two offsets, comments and literal contents blanked. */
    public String code(int from, int to) {
        return new String(code, from, to - from);
    }

    /** True when the offset is inside a comment. */
    public boolean inComment(int offset) {
        return comment.get(offset);
    }

    /** The offset of the bracket matching the one at {@code offset}, or -1 for none or no bracket there. */
    public int matching(int offset) {
        return match[offset];
    }

    /** The number of lines. */
    public int lines() {
        return lineStarts.length;
    }

    /** The offset where a 1-based line starts, clamped to the text. */
    public int lineStart(int line) {
        if (line < 1) {
            return 0;
        }
        return line > lineStarts.length ? code.length : lineStarts[line - 1];
    }

    /** The offset just past a 1-based line's last character, before its line break, clamped to the text. */
    public int lineEnd(int line) {
        if (line >= lineStarts.length) {
            return code.length;
        }
        return Math.max(lineStart(line), lineStarts[line] - 1);
    }

    /** The offset of a 1-based line and column, clamped to the line. */
    public int offset(int line, int column) {
        int start = lineStart(line);
        return Math.min(start + Math.max(column, 1) - 1, lineEnd(line));
    }

    /** The 1-based line of an offset. */
    public int lineOf(int offset) {
        int idx = Arrays.binarySearch(lineStarts, offset);
        return idx >= 0 ? idx + 1 : -idx - 1;
    }

    /** The comment text on a 1-based line, empty when it has none. */
    public String commentOn(int line) {
        StringBuilder out = new StringBuilder();
        for (int i = lineStart(line); i < lineEnd(line); i++) {
            if (comment.get(i)) {
                out.append(text.charAt(i));
            }
        }
        return out.toString();
    }

    /** The first offset at or after {@code from}, before {@code to}, whose code is not white space, or {@code to}. */
    public int skipSpace(int from, int to) {
        int i = from;
        while (i < to && Character.isWhitespace(code[i])) {
            i++;
        }
        return i;
    }

    /** The last offset before {@code from}, at or after {@code to}, whose code is not white space, or -1. */
    public int skipSpaceBack(int from, int to) {
        int i = from - 1;
        while (i >= to && Character.isWhitespace(code[i])) {
            i--;
        }
        return i >= to ? i : -1;
    }

    /** True for a character of a Java identifier. */
    public static boolean isWord(char c) {
        return Character.isJavaIdentifierPart(c) && c != '\0';
    }
}
