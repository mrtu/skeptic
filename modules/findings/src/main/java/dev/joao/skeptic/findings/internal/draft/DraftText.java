package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.findings.draft.ReviewDrafts;

/**
 * Draft text as stored: the user's and the agent's Markdown as given, apart from control characters (Unicode
 * {@code Cc}) other than tab and newline. Format characters such as bidi controls and zero-width spaces are kept, so
 * the client's pre-post check can show them (UX §5).
 */
final class DraftText {
    private DraftText() {}

    /**
     * {@code text} without control characters other than tab and newline. A carriage return goes too. A lone
     * surrogate, which no encoding can store, becomes U+FFFD, so what a save answers is what the next read gives.
     */
    static String clean(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) {
                out.append('\uFFFD');
            } else if (c == '\t' || c == '\n' || Character.getType(c) != Character.CONTROL) {
                out.appendCodePoint(c);
            }
        });
        return out.toString();
    }

    /** The length GitHub and the contract count: code points. */
    static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** At most {@link ReviewDrafts#TEXT_MAX} code points, cut with a note when longer. For generated text only. */
    static String capped(String text) {
        if (length(text) <= ReviewDrafts.TEXT_MAX) {
            return text;
        }
        String note = "\n\n(Cut at GitHub's limit.)";
        int keep = ReviewDrafts.TEXT_MAX - note.length();
        return text.substring(0, text.offsetByCodePoints(0, keep)) + note;
    }
}
