package dev.joao.skeptic.workflows.internal.text;

import java.util.regex.Pattern;

/**
 * The one cleaner for untrusted text this module shows or hands on: the live trace ({@code TraceText}) and the
 * commit subjects and authors of "since the last review" ({@code GitCommitLog}), so both follow the same rules (wave
 * UXa review, X-2).
 *
 * <ul>
 *   <li>Only the first {@value #INPUT_MAX} characters are looked at: what is shown is a few hundred at most, and the
 *       escape patterns stay linear (UX4-3).
 *   <li>ANSI escape sequences are removed whole: CSI ({@code ESC [} or the C1 {@code U+009B}, parameters, a final
 *       byte), OSC, DCS, SOS, PM and APC strings (to {@code BEL} or {@code ESC \}, at most {@value #STRING_MAX}
 *       characters), and any other two-character {@code ESC} sequence. A string with no terminator is not one: its
 *       introducer goes, and the text after it stays.
 *   <li>Line and paragraph separators ({@code U+2028}, {@code U+2029}) become line breaks, so a first line ends there.
 *   <li>Removed: control characters but tab and newline (C0, DEL, C1, a lone carriage return too), every format
 *       character (bidi controls, zero-width marks, the byte order mark, tag characters, soft hyphens), lone
 *       surrogates, private use and unassigned code points (UX4-5).
 * </ul>
 *
 * <p>Nothing is HTML-escaped: the client renders text nodes only, and the addendum quotes text in fenced blocks.
 */
public final class UntrustedText {

    /** The most characters of an input looked at. */
    public static final int INPUT_MAX = 4_096;

    /** The longest escape string removed whole. A longer one loses its introducer only. */
    static final int STRING_MAX = 256;

    /** The ellipsis that ends a cut string. */
    public static final String ELLIPSIS = "…";

    private static final Pattern ANSI = Pattern.compile("(?:\\x1B\\[|\\x{9B})[0-?]{0,64}[ -/]{0,16}[@-~]?"
            + "|(?:\\x1B[\\]PX^_]|[\\x{90}\\x{9D}\\x{98}\\x{9E}\\x{9F}])[^\\x07\\x1B\\x{9C}]{0," + STRING_MAX
            + "}(?:\\x07|\\x1B\\\\|\\x{9C})"
            + "|\\x1B[ -/]{0,16}[0-~]?");

    private UntrustedText() {}

    /** The text cleaned, keeping tab and newline, not cut. */
    public static String strip(String raw) {
        String bounded = raw.length() > INPUT_MAX ? raw.substring(0, INPUT_MAX) : raw;
        String noEscapes = ANSI.matcher(bounded).replaceAll("");
        StringBuilder out = new StringBuilder(noEscapes.length());
        noEscapes.codePoints().forEach(cp -> {
            if (cp == '\t' || cp == '\n') {
                out.appendCodePoint(cp);
            } else if (cp == 0x2028 || cp == 0x2029) {
                out.append('\n');
            } else if (shown(cp)) {
                out.appendCodePoint(cp);
            }
        });
        return out.toString();
    }

    /**
     * {@code text} as one line: cleaned, carriage returns, tabs and line breaks made spaces, stripped, and cut at
     * {@code limit} code points, the last an ellipsis when cut.
     */
    public static String line(String text, int limit) {
        String oneLine = strip(text.replace('\r', ' ')).replace('\n', ' ').replace('\t', ' ');
        return cut(oneLine.strip(), limit);
    }

    /** At most {@code maxCodePoints} code points, the last an ellipsis when the text was longer. */
    public static String cut(String text, int maxCodePoints) {
        if (maxCodePoints < 1) {
            throw new IllegalArgumentException("maxCodePoints must be positive");
        }
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int end = text.offsetByCodePoints(0, maxCodePoints - 1);
        return text.substring(0, end) + ELLIPSIS;
    }

    /** Whether a code point other than tab, newline and the separators is kept. */
    static boolean shown(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.SURROGATE,
                    Character.PRIVATE_USE,
                    Character.UNASSIGNED -> false;
            default -> true;
        };
    }
}
