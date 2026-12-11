package dev.joao.skeptic.core.model;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The canonical text form of a {@link CodeRef} ({@code docs/design/code-refs-and-annotations.md} §2.2):
 *
 * <pre>skeptic:&lt;sha&gt;:&lt;h|b&gt;:[&lt;path&gt;][:L&lt;start&gt;[-&lt;end&gt;]][:S&lt;symbol&gt;[:C&lt;callee&gt;]]</pre>
 *
 * <ul>
 *   <li>{@code :} separates fields and never appears raw inside one.
 *   <li>A path keeps {@code A-Z a-z 0-9 - . _ ~} and its {@code /} separators. A symbol keeps those and
 *       {@code $ ( ) , [ ]}. Every other character is written as the percent-encoded bytes of its UTF-8, in upper
 *       case hex.
 *   <li>The sha is 40 lower case hex, the side {@code h} or {@code b}, lines decimal without leading zeros, and the end
 *       only when it differs from the start.
 * </ul>
 *
 * <p>{@link #format} is the only writer, and {@link #parse} accepts exactly what it writes: any other spelling of a ref
 * (lower case hex, an encoded character that is kept, a raw one that is encoded, {@code L5-5}, a leading zero) is
 * refused, so {@code format(parse(s)) == s} for every {@code s} that parses and {@code parse(format(r)) == r} for every
 * ref. Parsing reads at most {@value CodeRef#TEXT_MAX} characters, once, and never throws.
 *
 * <p>Untrusted prose is never parsed into a ref (§2.3): a {@code path:line} in a finding body or a GitHub comment stays
 * text. The TypeScript twin is checked against the same vectors, {@code contracts/code-ref-vectors.json}.
 */
public final class CodeRefs {

    /** The scheme. A future incompatible form takes a new one ({@code skeptic2:}). */
    public static final String SCHEME = "skeptic";

    private static final String PREFIX = SCHEME + ":";
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern LINES = Pattern.compile("L([1-9][0-9]{0,7})(?:-([1-9][0-9]{0,7}))?");
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private CodeRefs() {}

    /** The canonical text form. */
    public static String format(CodeRef ref) {
        return write(ref.commit(), ref.side(), ref.path(), ref.lines(), ref.symbol(), ref.callee());
    }

    /** The ref {@code text} spells, or empty when it is not the canonical form of a valid ref. */
    public static Optional<CodeRef> parse(String text) {
        if (text.length() > CodeRef.TEXT_MAX || !text.startsWith(PREFIX)) {
            return Optional.empty();
        }
        String[] fields = text.substring(PREFIX.length()).split(":", -1);
        if (fields.length < 3 || fields.length > 6) {
            return Optional.empty();
        }
        if (!SHA.matcher(fields[0]).matches()) {
            return Optional.empty();
        }
        Side side;
        switch (fields[1]) {
            case "h" -> side = Side.HEAD;
            case "b" -> side = Side.BASE;
            default -> {
                return Optional.empty();
            }
        }
        try {
            Optional<RepoPath> path = Optional.empty();
            if (!fields[2].isEmpty()) {
                Optional<String> decoded = decode(fields[2], true);
                if (decoded.isEmpty()) {
                    return Optional.empty();
                }
                path = Optional.of(RepoPath.of(decoded.get()));
            }
            int i = 3;
            Optional<LineRange> lines = Optional.empty();
            if (i < fields.length && fields[i].startsWith("L")) {
                lines = lines(fields[i]);
                if (lines.isEmpty()) {
                    return Optional.empty();
                }
                i++;
            }
            Optional<SymbolId> symbol = Optional.empty();
            if (i < fields.length && fields[i].startsWith("S")) {
                symbol = symbol(fields[i]);
                if (symbol.isEmpty()) {
                    return Optional.empty();
                }
                i++;
            }
            Optional<SymbolId> callee = Optional.empty();
            if (i < fields.length && fields[i].startsWith("C")) {
                callee = symbol(fields[i]);
                if (callee.isEmpty()) {
                    return Optional.empty();
                }
                i++;
            }
            if (i != fields.length) {
                return Optional.empty();
            }
            return Optional.of(new CodeRef(CommitSha.of(fields[0]), side, path, lines, symbol, callee));
        } catch (IllegalArgumentException e) {
            // A field that decodes but breaks a value type's rule (`..`, a forbidden character, a bound)
            return Optional.empty();
        }
    }

    /** The length of the text form, for {@link CodeRef}'s bound. */
    static int formattedLength(
            CommitSha commit,
            Side side,
            Optional<RepoPath> path,
            Optional<LineRange> lines,
            Optional<SymbolId> symbol,
            Optional<SymbolId> callee) {
        return write(commit, side, path, lines, symbol, callee).length();
    }

    private static String write(
            CommitSha commit,
            Side side,
            Optional<RepoPath> path,
            Optional<LineRange> lines,
            Optional<SymbolId> symbol,
            Optional<SymbolId> callee) {
        StringBuilder out = new StringBuilder(PREFIX).append(commit.hex()).append(side == Side.HEAD ? ":h:" : ":b:");
        path.ifPresent(p -> encode(p.value(), true, out));
        lines.ifPresent(l -> {
            out.append(":L").append(l.start());
            if (l.end() != l.start()) {
                out.append('-').append(l.end());
            }
        });
        symbol.ifPresent(s -> encode(s.value(), false, out.append(":S")));
        callee.ifPresent(s -> encode(s.value(), false, out.append(":C")));
        return out.toString();
    }

    private static Optional<LineRange> lines(String field) {
        Matcher m = LINES.matcher(field);
        if (!m.matches()) {
            return Optional.empty();
        }
        int start = Integer.parseInt(m.group(1));
        String endText = m.group(2);
        if (endText == null) {
            return Optional.of(LineRange.line(start));
        }
        int end = Integer.parseInt(endText);
        // `L5-5` is not canonical, `L5-4` is not a range
        return end > start ? Optional.of(LineRange.of(start, end)) : Optional.empty();
    }

    private static Optional<SymbolId> symbol(String field) {
        return decode(field.substring(1), false).map(SymbolId::of);
    }

    /** Whether an ASCII character is written as itself. */
    private static boolean kept(char c, boolean path) {
        if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
            return true;
        }
        return switch (c) {
            case '-', '.', '_', '~' -> true;
            case '/' -> path;
            case '$', '(', ')', ',', '[', ']' -> !path;
            default -> false;
        };
    }

    private static void encode(String text, boolean path, StringBuilder out) {
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if (c < 0x80 && kept(c, path)) {
                out.append(c);
            } else {
                out.append('%').append(HEX[(b >> 4) & 0xF]).append(HEX[b & 0xF]);
            }
        }
    }

    /**
     * The text a field spells, or empty when it holds a character neither kept nor percent-encoded, a malformed or
     * lower case escape, bytes that are not UTF-8, or any spelling {@link #encode} would not write.
     */
    private static Optional<String> decode(String field, boolean path) {
        if (field.isEmpty()) {
            return Optional.empty();
        }
        byte[] bytes = new byte[field.length()];
        int n = 0;
        for (int i = 0; i < field.length(); i++) {
            char c = field.charAt(i);
            if (c == '%') {
                if (i + 2 >= field.length()) {
                    return Optional.empty();
                }
                int hi = upperHex(field.charAt(i + 1));
                int lo = upperHex(field.charAt(i + 2));
                if (hi < 0 || lo < 0) {
                    return Optional.empty();
                }
                bytes[n++] = (byte) (hi << 4 | lo);
                i += 2;
            } else if (c < 0x80 && kept(c, path)) {
                bytes[n++] = (byte) c;
            } else {
                return Optional.empty();
            }
        }
        String text;
        try {
            text = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, n))
                    .toString();
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
        StringBuilder again = new StringBuilder(field.length());
        encode(text, path, again);
        return again.toString().equals(field) ? Optional.of(text) : Optional.empty();
    }

    private static int upperHex(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }
}
