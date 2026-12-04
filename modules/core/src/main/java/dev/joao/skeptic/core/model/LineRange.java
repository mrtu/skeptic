package dev.joao.skeptic.core.model;

/** A 1-based, inclusive range of lines. A single line has {@code start == end}. */
public record LineRange(int start, int end) {
    public LineRange {
        Checks.require(start >= 1, "line ranges are 1-based: " + start);
        Checks.require(end >= start, "end before start: " + start + "-" + end);
    }

    public static LineRange of(int start, int end) {
        return new LineRange(start, end);
    }

    public static LineRange line(int line) {
        return new LineRange(line, line);
    }

    public int length() {
        return end - start + 1;
    }

    public boolean contains(int line) {
        return line >= start && line <= end;
    }

    public boolean overlaps(LineRange other) {
        return start <= other.end && other.start <= end;
    }

    public LineRange shift(int delta) {
        return new LineRange(start + delta, end + delta);
    }

    /** {@code 12} or {@code 12-14}, the form review files use. */
    @Override
    public String toString() {
        return start == end ? Integer.toString(start) : start + "-" + end;
    }
}
