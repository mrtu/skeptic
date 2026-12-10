package dev.joao.skeptic.workflows.internal.trace;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Makes a string from the agent's stream safe to send as plain text (UX §4, DESIGN §11.4). It removes ANSI escape
 * sequences, C0 and C1 control characters but tab and newline, bidi controls and lone surrogates, then cuts the
 * rest at a limit in code points, with an ellipsis as its last character when it was cut. Nothing is HTML-escaped:
 * the client renders text nodes only.
 */
public final class TraceText {

    /** The ellipsis that ends a cut string. */
    static final String ELLIPSIS = "…";

    /**
     * ANSI escapes: CSI ({@code ESC [} or the C1 {@code U+009B}, parameters, a final byte), OSC, DCS, SOS, PM and
     * APC strings (to {@code BEL} or {@code ESC \}), and any other two-character {@code ESC} sequence. A string
     * with no terminator is not one: its introducer goes, and the text after it stays.
     */
    private static final Pattern ANSI = Pattern.compile("(?:\\x1B\\[|\\x{9B})[0-?]*[ -/]*[@-~]?"
            + "|(?:\\x1B[\\]PX^_]|[\\x{90}\\x{9D}\\x{98}\\x{9E}\\x{9F}])[^\\x07\\x1B\\x{9C}]*(?:\\x07|\\x1B\\\\|\\x{9C})"
            + "|\\x1B[ -/]*[0-~]?");

    /** C0 but tab and newline, DEL, C1, and the bidi embeddings, overrides, isolates and marks. */
    private static final Pattern UNSAFE =
            Pattern.compile("[\\x00-\\x08\\x0B-\\x1F\\x7F-\\x{9F}\\x{200E}\\x{200F}\\x{202A}-\\x{202E}"
                    + "\\x{2066}-\\x{2069}\\x{061C}]");

    private TraceText() {}

    /** The cleaned text cut at {@code maxCodePoints}, empty when nothing is left. */
    public static Optional<String> clean(String raw, int maxCodePoints) {
        String cleaned = cut(strip(raw), maxCodePoints);
        return cleaned.isBlank() ? Optional.empty() : Optional.of(cleaned);
    }

    /** The first line of the cleaned text, cut at {@code maxCodePoints}. */
    public static Optional<String> firstLine(String raw, int maxCodePoints) {
        String stripped = strip(raw).strip();
        int end = stripped.indexOf('\n');
        return clean(end < 0 ? stripped : stripped.substring(0, end), maxCodePoints);
    }

    /** Removes escapes, control characters, bidi controls and lone surrogates, keeping tab and newline. */
    static String strip(String raw) {
        String noEscapes = ANSI.matcher(raw).replaceAll("");
        String noControls = UNSAFE.matcher(noEscapes).replaceAll("");
        StringBuilder out = new StringBuilder(noControls.length());
        noControls.codePoints().forEach(cp -> {
            // A lone surrogate comes out of codePoints() as itself, a pair as one supplementary code point
            if (cp < Character.MIN_SURROGATE || cp > Character.MAX_SURROGATE) {
                out.appendCodePoint(cp);
            }
        });
        return out.toString();
    }

    /** At most {@code maxCodePoints} code points, the last an ellipsis when the text was longer. */
    static String cut(String text, int maxCodePoints) {
        if (maxCodePoints < 1) {
            throw new IllegalArgumentException("maxCodePoints must be positive");
        }
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int end = text.offsetByCodePoints(0, maxCodePoints - 1);
        return text.substring(0, end) + ELLIPSIS;
    }
}
