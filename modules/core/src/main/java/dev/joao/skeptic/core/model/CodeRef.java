package dev.joao.skeptic.core.model;

import java.util.Optional;

/**
 * A place in code at a commit ({@code docs/design/code-refs-and-annotations.md} §2): lines in a file, a symbol, or a
 * call edge, with one canonical text form written by {@link CodeRefs#format} and read by {@link CodeRefs#parse}.
 *
 * <p>Every {@code CodeRef} can be written and read back unchanged: the constructor holds the bounds of §2.3, so
 * {@code CodeRefs.parse(CodeRefs.format(ref))} is {@code ref} for every ref that can be built.
 *
 * <ul>
 *   <li>A ref needs a path or a symbol. Lines need a path, a callee needs a symbol.
 *   <li>Lines are 1 to {@value #LINE_MAX}, at most {@value #SPAN_MAX} of them.
 *   <li>A path is at most {@value #PATH_MAX} code points, a symbol and a callee at most {@value #SYMBOL_MAX}, and none
 *       holds a control, format (bidi, zero-width), separator, private use or lone surrogate character.
 *   <li>The text form is at most {@value #TEXT_MAX} characters.
 * </ul>
 *
 * @param commit the commit whose blob the lines are in: the head for {@link Side#HEAD}, the merge-base for
 *     {@link Side#BASE}, as {@link Anchor} has it
 * @param side which column of a PR diff the lines belong to, kept because a ref outlives the PR's heads
 * @param symbol the declaration the ref is about, or the caller of an edge
 * @param callee present for a call edge: {@code symbol} calls {@code callee}, and {@code lines}, when present, are the
 *     call site
 */
public record CodeRef(
        CommitSha commit,
        Side side,
        Optional<RepoPath> path,
        Optional<LineRange> lines,
        Optional<SymbolId> symbol,
        Optional<SymbolId> callee) {

    /** The most characters of the text form. */
    public static final int TEXT_MAX = 4_096;

    /** The most code points of a path. */
    public static final int PATH_MAX = 1_024;

    /** The most code points of a symbol or callee, as the code API's {@code SymbolQuery}. */
    public static final int SYMBOL_MAX = 2_048;

    /** The highest line number. */
    public static final int LINE_MAX = 10_000_000;

    /** The most lines a ref spans. */
    public static final int SPAN_MAX = 5_000;

    /** What a ref is anchored on, from the fields it has. */
    public enum Anchoring {
        /** A path without lines. */
        FILE,
        /** A path and lines, no symbol. */
        LINES,
        /** A symbol, with its declaration's path and lines when known. */
        SYMBOL,
        /** A caller and a callee, with the call site's path and lines when known. */
        EDGE
    }

    public CodeRef {
        Checks.require(path.isPresent() || symbol.isPresent(), "a code ref needs a path or a symbol");
        Checks.require(lines.isEmpty() || path.isPresent(), "lines need a path");
        Checks.require(callee.isEmpty() || symbol.isPresent(), "a callee needs a symbol");
        lines.ifPresent(CodeRef::checkLines);
        path.ifPresent(p -> checkText(p.value(), PATH_MAX, "path"));
        symbol.ifPresent(s -> checkText(s.value(), SYMBOL_MAX, "symbol"));
        callee.ifPresent(s -> checkText(s.value(), SYMBOL_MAX, "callee"));
        Checks.require(
                CodeRefs.formattedLength(commit, side, path, lines, symbol, callee) <= TEXT_MAX,
                "the text form is longer than " + TEXT_MAX + " characters");
    }

    /** Lines in a file. */
    public static CodeRef lines(CommitSha commit, Side side, RepoPath path, LineRange lines) {
        return new CodeRef(commit, side, Optional.of(path), Optional.of(lines), Optional.empty(), Optional.empty());
    }

    /** A whole file. */
    public static CodeRef file(CommitSha commit, Side side, RepoPath path) {
        return new CodeRef(commit, side, Optional.of(path), Optional.empty(), Optional.empty(), Optional.empty());
    }

    /** A symbol whose declaration is not known here, resolved when shown. */
    public static CodeRef symbol(CommitSha commit, Side side, SymbolId symbol) {
        return new CodeRef(commit, side, Optional.empty(), Optional.empty(), Optional.of(symbol), Optional.empty());
    }

    /** A symbol with its declaration's path and lines. */
    public static CodeRef declaration(CommitSha commit, Side side, SymbolId symbol, RepoPath path, LineRange lines) {
        return new CodeRef(commit, side, Optional.of(path), Optional.of(lines), Optional.of(symbol), Optional.empty());
    }

    /** A call edge without its call site. */
    public static CodeRef edge(CommitSha commit, Side side, SymbolId caller, SymbolId callee) {
        return new CodeRef(commit, side, Optional.empty(), Optional.empty(), Optional.of(caller), Optional.of(callee));
    }

    /** A call edge at its call site. */
    public static CodeRef call(
            CommitSha commit, Side side, SymbolId caller, SymbolId callee, RepoPath path, LineRange site) {
        return new CodeRef(
                commit, side, Optional.of(path), Optional.of(site), Optional.of(caller), Optional.of(callee));
    }

    /** What the ref is anchored on. */
    public Anchoring anchoring() {
        if (callee.isPresent()) {
            return Anchoring.EDGE;
        }
        if (symbol.isPresent()) {
            return Anchoring.SYMBOL;
        }
        return lines.isPresent() ? Anchoring.LINES : Anchoring.FILE;
    }

    /** The canonical text form, as {@link CodeRefs#format}. */
    @Override
    public String toString() {
        return CodeRefs.format(this);
    }

    private static void checkLines(LineRange lines) {
        Checks.require(lines.end() <= LINE_MAX, "line beyond " + LINE_MAX + ": " + lines.end());
        Checks.require(lines.length() <= SPAN_MAX, "more than " + SPAN_MAX + " lines: " + lines);
    }

    private static void checkText(String text, int max, String what) {
        Checks.require(text.codePointCount(0, text.length()) <= max, what + " longer than " + max + " code points");
        text.codePoints()
                .forEach(cp -> Checks.require(
                        allowed(cp), what + " holds a forbidden character U+" + Integer.toHexString(cp)));
    }

    /**
     * Whether a code point may appear in a path or symbol: not a control (C0, DEL, C1), format (bidi controls,
     * zero-width marks, the byte order mark, tag characters), line or paragraph separator, private use or lone
     * surrogate character. The TypeScript twin uses the same general categories ({@code Cc Cf Zl Zp Co Cs}).
     */
    static boolean allowed(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.PRIVATE_USE,
                    Character.SURROGATE -> false;
            default -> true;
        };
    }
}
