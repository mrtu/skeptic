package dev.joao.skeptic.workflows.internal.since;

/** Untrusted text from git (commit subjects, author names) made one bounded line. */
public final class UntrustedText {

    private UntrustedText() {}

    /**
     * {@code text} as one line: control and format characters (bidi overrides, zero-width marks) and line separators
     * removed, tabs and line breaks made spaces, stripped, and cut at {@code limit} code points, the last an ellipsis
     * when cut.
     */
    public static String line(String text, int limit) {
        var out = new StringBuilder(Math.min(text.length(), limit * 2));
        text.codePoints().forEach(cp -> {
            if (cp == '\n' || cp == '\r' || cp == '\t') {
                out.append(' ');
                return;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE
                    || type == Character.UNASSIGNED) {
                return;
            }
            out.appendCodePoint(cp);
        });
        String clean = out.toString().strip();
        if (clean.codePointCount(0, clean.length()) <= limit) {
            return clean;
        }
        return clean.substring(0, clean.offsetByCodePoints(0, limit - 1)) + "…";
    }
}
