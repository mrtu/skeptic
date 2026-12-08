package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.findings.internal.anchors.WhereGrammar;
import java.util.List;

/**
 * One location named in a finding's {@code Where} field, as written: a path or a bare basename, and its line
 * ranges.
 *
 * @param path the path as written, which may be repo-rooted, a suffix of a repo path, or a bare basename
 * @param lines the ranges cited, in the order written. Empty when the location names a whole file
 */
public record WhereLocation(String path, List<LineRange> lines) {

    /** A longer {@code Where} has no locations: no finding cites that much, and the field comes from the agent. */
    public static final int MAX_LENGTH = 16_384;

    /** The ranges kept for one location. Later ones are dropped. */
    public static final int MAX_RANGES = 100;

    public WhereLocation {
        if (path.isBlank()) {
            throw new IllegalArgumentException("blank Where path");
        }
        lines = List.copyOf(lines);
    }

    /**
     * Parses a {@code Where} field (backticks already stripped by the review file parser, though they are accepted).
     *
     * <p>Accepted forms, any number separated by commas, semicolons or words: {@code path:12}, {@code path:12-14},
     * {@code path:74,93,140-142}, {@code path lines 12-14}, {@code path#L12-L14}, a continuation {@code :20-24} that
     * reuses the previous path, and a path without lines (a whole file). URLs and method calls such as
     * {@code app.deleted()} are ignored. A path without lines counts only when it contains a {@code /} or has a known
     * source extension or name, so prose such as {@code e.g.} is never a location. Duplicates are merged.
     */
    public static List<WhereLocation> parse(String where) {
        return WhereGrammar.parse(where);
    }

    /** True when the location names lines rather than a whole file. */
    public boolean hasLines() {
        return !lines.isEmpty();
    }

    /** The file name part of {@link #path()}. */
    public String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
