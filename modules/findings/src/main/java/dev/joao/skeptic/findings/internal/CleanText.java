package dev.joao.skeptic.findings.internal;

/**
 * Untrusted text as a thread, a proposal's rationale or a rejection stores it (finding-threads §1): as given, apart from
 * control characters. A line break ({@code \n}, or {@code \r\n} made one) and a tab are kept, every other control
 * character (C0, DEL, C1, a lone carriage return) and a lone surrogate is removed. Unlike {@code
 * workflows.text.UntrustedText}, which this module may not depend on, format characters (bidi controls, zero-width
 * joiners) and HTML are kept: the client shows them as markers and text, and a reviewer may need to see what the agent
 * or a pasted log really said.
 */
public final class CleanText {
    private CleanText() {}

    /** The text with control characters removed, line breaks and tabs kept. */
    public static String clean(String raw) {
        String text = raw.replace("\r\n", "\n");
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            boolean loneSurrogate = cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE;
            if (cp == '\n' || cp == '\t' || (!Character.isISOControl(cp) && !loneSurrogate)) {
                out.appendCodePoint(cp);
            }
        }
        return out.toString();
    }

    /** The number of code points, which every bound of untrusted text counts. */
    public static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** The text as one line: runs of white space, line breaks included, made one space, and stripped. */
    public static String oneLine(String text) {
        return clean(text).replaceAll("\\s+", " ").strip();
    }
}
