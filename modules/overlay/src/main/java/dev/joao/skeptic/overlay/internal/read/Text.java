package dev.joao.skeptic.overlay.internal.read;

/**
 * Cleans overlay prose before it reaches prompts and the UI (DESIGN §14): control and format characters go (bidi
 * overrides, zero-width characters, escape sequences), apart from newline and tab, and the text is cut.
 */
public final class Text {
    /** Appended to text that was cut, within the limit. */
    public static final String CUT_MARK = "…";

    /** Limit for identifiers, statuses, names and paths. */
    public static final int MAX_NAME_CHARS = 1_024;

    private Text() {}

    /** The text without unsafe characters, trimmed, and cut to at most {@code max} characters. */
    public static String clean(String raw, int max) {
        return clean(raw, max, false);
    }

    /** As {@link #clean}, on one line: newlines and tabs become spaces. For identifiers, statuses and paths. */
    public static String cleanLine(String raw, int max) {
        return clean(raw, max, true);
    }

    /**
     * Stops reading once the text kept is sure to be cut, so a huge input costs no more than the limit: past {@code max}
     * characters from the first to the last one that is not whitespace.
     */
    private static String clean(String raw, int max, boolean oneLine) {
        StringBuilder out = new StringBuilder(Math.min(raw.length(), max + 2));
        int first = -1;
        int i = 0;
        while (i < raw.length()) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (oneLine && (cp == '\n' || cp == '\t' || cp == '\r')) {
                cp = ' ';
            }
            if (!keep(cp)) {
                continue;
            }
            out.appendCodePoint(cp);
            if (!Character.isWhitespace(cp)) {
                if (first < 0) {
                    first = out.length() - Character.charCount(cp);
                }
                if (out.length() - first > max) {
                    break;
                }
            }
        }
        String trimmed = out.toString().strip();
        return cut(trimmed, max);
    }

    private static boolean keep(int cp) {
        if (cp == '\n' || cp == '\t') {
            return true;
        }
        int type = Character.getType(cp);
        return type != Character.CONTROL
                && type != Character.FORMAT
                && type != Character.SURROGATE
                && type != Character.UNASSIGNED
                && type != Character.PRIVATE_USE
                && type != Character.LINE_SEPARATOR
                && type != Character.PARAGRAPH_SEPARATOR;
    }

    private static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = Math.max(0, max - CUT_MARK.length());
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end).stripTrailing() + CUT_MARK;
    }
}
