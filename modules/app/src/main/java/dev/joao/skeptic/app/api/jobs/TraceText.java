package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.workflows.text.UntrustedText;

/**
 * Makes a string from the agent's stream safe to show as plain text in a trace slice (UX §4, DESIGN §11.4), with the
 * one cleaner the live trace's steps use too, {@code workflows}' {@link UntrustedText} (wave UXa review, X-2): escape
 * sequences go whole (strings up to 1 KiB), then controls but tab and newline, DEL, bidi and other format characters,
 * lone surrogates, private use and unassigned code points, and a line or paragraph separator becomes a line break. The
 * raw text is cut before it is cleaned, so the work is linear in a bounded input, and the result is cut to a limit in
 * UTF-8 bytes with an ellipsis. Nothing is HTML-escaped: the client renders text nodes only.
 */
final class TraceText {

    /** The ellipsis that ends a cut string. */
    static final String ELLIPSIS = UntrustedText.ELLIPSIS;

    private TraceText() {}

    /** The cleaned text, at most {@code maxBytes} bytes of UTF-8, the last character an ellipsis when it was cut. */
    static String clean(String raw, int maxBytes) {
        return UntrustedText.cleanUtf8(raw, maxBytes);
    }
}
