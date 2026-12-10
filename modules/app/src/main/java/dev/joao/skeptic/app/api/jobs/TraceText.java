package dev.joao.skeptic.app.api.jobs;

import java.nio.charset.StandardCharsets;

/**
 * Makes a string from the agent's stream safe to show as plain text in a trace slice (UX §4, DESIGN §11.4), by the
 * rules of the live trace's cleaner and the wave UXa review's additions to them (UX4-3, UX4-5): escape sequences go
 * whole, then C0 and C1 controls but tab and newline, DEL, bidi controls, format characters ({@code Cf}: zero-width
 * and tag characters), line and paragraph separators and lone surrogates. The raw text is cut before it is cleaned,
 * so the work is linear in a bounded input, and the result is cut to a limit in UTF-8 bytes with an ellipsis. Nothing
 * is HTML-escaped: the client renders text nodes only.
 *
 * <p>The same rules as {@code workflows}' {@code TraceText}, kept here until the shared cleaner of FIX-24 (X-2) is
 * public: the app can't reach another module's internals.
 */
final class TraceText {

    /** The ellipsis that ends a cut string. */
    static final String ELLIPSIS = "…";

    /** How far an escape string (OSC, DCS and the like) is searched for its end. */
    static final int ESCAPE_LOOKAHEAD = 1_024;

    private TraceText() {}

    /** The cleaned text, at most {@code maxBytes} bytes of UTF-8, the last character an ellipsis when it was cut. */
    static String clean(String raw, int maxBytes) {
        // At most four bytes a character are kept, so this many characters always fill the limit
        int rawLimit = maxBytes * 4 + ESCAPE_LOOKAHEAD;
        boolean cutRaw = raw.length() > rawLimit;
        String bounded = cutRaw ? raw.substring(0, rawLimit) : raw;
        String stripped = strip(bounded);
        return cutBytes(stripped, maxBytes, cutRaw);
    }

    /** Removes escape sequences and every unsafe character, in one pass. */
    static String strip(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        int i = 0;
        int n = raw.length();
        while (i < n) {
            char c = raw.charAt(i);
            if (c == 0x1B) {
                i = afterEscape(raw, i);
                continue;
            }
            if (c == 0x9B) {
                i = afterCsi(raw, i + 1);
                continue;
            }
            int cp = raw.codePointAt(i);
            int width = Character.charCount(cp);
            if (safe(cp)) {
                out.appendCodePoint(cp);
            }
            i += width;
        }
        return out.toString();
    }

    /** Where the text goes on after an escape sequence that starts with ESC at {@code at}. */
    private static int afterEscape(String raw, int at) {
        int i = at + 1;
        if (i >= raw.length()) {
            return i;
        }
        char next = raw.charAt(i);
        if (next == '[') {
            return afterCsi(raw, i + 1);
        }
        if (next == ']' || next == 'P' || next == 'X' || next == '^' || next == '_') {
            // A string to BEL or ST, searched a bounded distance: without an end, only its introducer goes
            int limit = Math.min(raw.length(), i + 1 + ESCAPE_LOOKAHEAD);
            for (int j = i + 1; j < limit; j++) {
                char d = raw.charAt(j);
                if (d == 0x07 || d == 0x9C) {
                    return j + 1;
                }
                if (d == 0x1B && j + 1 < raw.length() && raw.charAt(j + 1) == '\\') {
                    return j + 2;
                }
            }
            return i + 1;
        }
        // Any other two-character sequence: intermediates, then one final character
        while (i < raw.length() && raw.charAt(i) >= 0x20 && raw.charAt(i) <= 0x2F) {
            i++;
        }
        if (i < raw.length() && raw.charAt(i) >= 0x30 && raw.charAt(i) <= 0x7E) {
            i++;
        }
        return i;
    }

    /** Where the text goes on after a control sequence's parameters, intermediates and final byte. */
    private static int afterCsi(String raw, int from) {
        int i = from;
        while (i < raw.length() && raw.charAt(i) >= 0x30 && raw.charAt(i) <= 0x3F) {
            i++;
        }
        while (i < raw.length() && raw.charAt(i) >= 0x20 && raw.charAt(i) <= 0x2F) {
            i++;
        }
        if (i < raw.length() && raw.charAt(i) >= 0x40 && raw.charAt(i) <= 0x7E) {
            i++;
        }
        return i;
    }

    /** Whether a code point may be shown: tab, newline and printable text, never a control or invisible format. */
    static boolean safe(int cp) {
        if (cp == '\t' || cp == '\n') {
            return true;
        }
        if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) {
            return false;
        }
        return switch (Character.getType(cp)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.UNASSIGNED,
                    Character.PRIVATE_USE -> false;
            default -> true;
        };
    }

    /** At most {@code maxBytes} bytes of UTF-8, never inside a character, ending in an ellipsis when cut. */
    static String cutBytes(String text, int maxBytes, boolean alreadyCut) {
        if (!alreadyCut && text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return text;
        }
        int budget = maxBytes - ELLIPSIS.getBytes(StandardCharsets.UTF_8).length;
        StringBuilder out = new StringBuilder();
        int used = 0;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            int bytes = cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
            if (used + bytes > budget) {
                break;
            }
            out.appendCodePoint(cp);
            used += bytes;
            i += Character.charCount(cp);
        }
        return out + ELLIPSIS;
    }
}
