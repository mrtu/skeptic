package dev.joao.skeptic.workflows.internal.trace;

import dev.joao.skeptic.workflows.internal.text.UntrustedText;
import java.util.Optional;

/**
 * Makes a string from the agent's stream safe to send as plain text (UX §4, DESIGN §11.4), with the module's one
 * cleaner, {@link UntrustedText}: escape sequences, control and format characters, lone surrogates, private use and
 * unassigned code points removed, line separators made line breaks, then the rest cut at a limit in code points,
 * with an ellipsis as its last character when it was cut. Nothing is HTML-escaped: the client renders text nodes
 * only.
 */
public final class TraceText {

    /** The ellipsis that ends a cut string. */
    static final String ELLIPSIS = UntrustedText.ELLIPSIS;

    private TraceText() {}

    /** The cleaned text cut at {@code maxCodePoints}, empty when nothing is left. */
    public static Optional<String> clean(String raw, int maxCodePoints) {
        String cleaned = cut(strip(raw), maxCodePoints);
        return cleaned.isBlank() ? Optional.empty() : Optional.of(cleaned);
    }

    /** The first line of the cleaned text, cut at {@code maxCodePoints}. A line separator ends a line too. */
    public static Optional<String> firstLine(String raw, int maxCodePoints) {
        String stripped = strip(raw).strip();
        int end = stripped.indexOf('\n');
        return clean(end < 0 ? stripped : stripped.substring(0, end), maxCodePoints);
    }

    /** The cleaned text, keeping tab and newline (see {@link UntrustedText#strip}). */
    static String strip(String raw) {
        return UntrustedText.strip(raw);
    }

    /** At most {@code maxCodePoints} code points, the last an ellipsis when the text was longer. */
    static String cut(String text, int maxCodePoints) {
        return UntrustedText.cut(text, maxCodePoints);
    }
}
