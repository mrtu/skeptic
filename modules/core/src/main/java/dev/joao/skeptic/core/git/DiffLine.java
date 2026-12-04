package dev.joao.skeptic.core.git;

import java.util.OptionalInt;

/**
 * One line of a hunk.
 *
 * @param baseLine the line number at the base, absent for an added line
 * @param headLine the line number at the head, absent for a removed line
 * @param text the line without its terminator
 * @param noNewlineAtEnd true when this is the last line of its file and has no terminator
 */
public record DiffLine(Kind kind, OptionalInt baseLine, OptionalInt headLine, String text, boolean noNewlineAtEnd) {
    public enum Kind {
        CONTEXT,
        ADDED,
        REMOVED
    }

    public static DiffLine context(int base, int head, String text) {
        return new DiffLine(Kind.CONTEXT, OptionalInt.of(base), OptionalInt.of(head), text, false);
    }

    public static DiffLine added(int head, String text) {
        return new DiffLine(Kind.ADDED, OptionalInt.empty(), OptionalInt.of(head), text, false);
    }

    public static DiffLine removed(int base, String text) {
        return new DiffLine(Kind.REMOVED, OptionalInt.of(base), OptionalInt.empty(), text, false);
    }
}
