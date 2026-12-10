package dev.joao.skeptic.workflows.text;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * The one cleaner for untrusted text Skeptic shows or hands on: the live trace ({@code TraceText}), the app's trace
 * endpoint ({@link #cleanUtf8}), the commit subjects and authors of "since the last review" ({@code GitCommitLog})
 * and the Review log headings a job records, so all follow the same rules (wave UXa review, X-2, FIX-27).
 *
 * <ul>
 *   <li>{@link #strip} and {@link #line} look at the first {@value #INPUT_MAX} characters only: what is shown is a few
 *       hundred at most. {@link #cleanUtf8} looks at four characters a byte of its limit and one escape string more.
 *       Every pattern is possessive, so cleaning stays linear in the bounded input (UX4-3).
 *   <li>ANSI escape sequences are removed whole: CSI ({@code ESC [} or the C1 {@code U+009B}, parameters, a final
 *       byte), OSC, DCS, SOS, PM and APC strings (to {@code BEL} or {@code ESC \}, at most {@value #STRING_MAX}
 *       characters), and any other two-character {@code ESC} sequence. A string with no terminator is not one: its
 *       introducer goes, and the text after it stays.
 *   <li>Line and paragraph separators ({@code U+2028}, {@code U+2029}) become line breaks in {@link #strip} and
 *       {@link #line}, so a first line ends there. {@link #cleanUtf8} removes them, as the trace endpoint always did:
 *       neither form ever emits one.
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

    /**
     * The longest escape string removed whole, as far as the trace endpoint searched for its end. A longer one loses
     * its introducer only.
     */
    static final int STRING_MAX = 1_024;

    /** The ellipsis that ends a cut string. */
    public static final String ELLIPSIS = "…";

    private static final int ELLIPSIS_BYTES = ELLIPSIS.getBytes(StandardCharsets.UTF_8).length;

    // Possessive throughout: no class can match what follows it, so nothing is given back and each start is tried once
    private static final Pattern ANSI = Pattern.compile("(?:\\x1B\\[|\\x{9B})[0-?]*+[ -/]*+[@-~]?+"
            + "|(?:\\x1B[\\]PX^_]|[\\x{90}\\x{9D}\\x{98}\\x{9E}\\x{9F}])[^\\x07\\x1B\\x{9C}]{0," + STRING_MAX
            + "}+(?:\\x07|\\x1B\\\\|\\x{9C})"
            + "|\\x1B[ -/]*+[0-~]?+");

    private UntrustedText() {}

    /** The text cleaned, keeping tab and newline, not cut. Only the first {@value #INPUT_MAX} characters are read. */
    public static String strip(String raw) {
        return strip(raw, INPUT_MAX, true);
    }

    /**
     * The cleaned text in at most {@code maxBytes} bytes of UTF-8, never cut inside a character, its last character an
     * ellipsis when it was cut: the form the app's trace endpoint serves. The same rules as {@link #strip}, but line and
     * paragraph separators are removed rather than made line breaks, so the endpoint stays as strict as it was. At most
     * {@code maxBytes} × 4 + {@value #STRING_MAX} characters of {@code raw} are read, enough to fill the limit once
     * escapes are removed, and when there were more the result is marked cut.
     */
    public static String cleanUtf8(String raw, int maxBytes) {
        if (maxBytes < ELLIPSIS_BYTES) {
            throw new IllegalArgumentException("maxBytes must leave room for the ellipsis");
        }
        int inputMax = maxBytes * 4 + STRING_MAX;
        boolean cutRaw = raw.length() > inputMax;
        return cutUtf8(strip(raw, inputMax, false), maxBytes, cutRaw);
    }

    /** At most {@code maxBytes} bytes of UTF-8, never inside a character, ending in an ellipsis when cut. */
    static String cutUtf8(String text, int maxBytes, boolean alreadyCut) {
        if (!alreadyCut && text.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return text;
        }
        int budget = maxBytes - ELLIPSIS_BYTES;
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

    private static String strip(String raw, int inputMax, boolean separatorsBreakLines) {
        String bounded = raw.length() > inputMax ? raw.substring(0, inputMax) : raw;
        String noEscapes = ANSI.matcher(bounded).replaceAll("");
        StringBuilder out = new StringBuilder(noEscapes.length());
        noEscapes.codePoints().forEach(cp -> {
            if (cp == '\t' || cp == '\n') {
                out.appendCodePoint(cp);
            } else if ((cp == 0x2028 || cp == 0x2029) && separatorsBreakLines) {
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
