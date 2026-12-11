package dev.joao.skeptic.analyse.internal.signals;

/**
 * Untrusted text (file names, code, schema names) made safe for a signal's message: in double quotes, cut, with
 * quotes, backslashes, control, format and line separator characters escaped, so it reads as data and never as prose
 * or markup.
 */
public final class Quote {
    /** The longest quoted excerpt, in code points before escaping. */
    public static final int MAX = 80;

    private Quote() {}

    /** The text quoted and cut at {@link #MAX} code points. */
    public static String of(String text) {
        return of(text, MAX);
    }

    /** The text quoted and cut at {@code max} code points, an ellipsis marking the cut. */
    public static String of(String text, int max) {
        StringBuilder out = new StringBuilder(Math.min(text.length(), max) + 8).append('"');
        int count = 0;
        int i = 0;
        while (i < text.length()) {
            if (count == max) {
                out.append('…');
                break;
            }
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            count++;
            if (cp == '"' || cp == '\\') {
                out.append('\\').appendCodePoint(cp);
            } else if (cp == '\n') {
                out.append("\\n");
            } else if (cp == '\t') {
                out.append("\\t");
            } else if (unsafe(cp)) {
                out.append(String.format("\\u%04X", cp));
            } else {
                out.appendCodePoint(cp);
            }
        }
        return out.append('"').toString();
    }

    private static boolean unsafe(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL
                || type == Character.FORMAT
                || type == Character.LINE_SEPARATOR
                || type == Character.PARAGRAPH_SEPARATOR
                || type == Character.SURROGATE
                || type == Character.PRIVATE_USE
                || type == Character.UNASSIGNED;
    }

    /** The text cut at {@code max} characters without splitting a surrogate pair, an ellipsis marking the cut. */
    public static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = max - 1;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }
}
