package dev.joao.skeptic.core.code;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The entry point paths {@link CodeIntel#searchPaths} found.
 *
 * @param paths one shortest path per reachable entry point
 * @param truncated true when the search stopped at a limit on the symbols it visits or the paths it returns, so
 *     entry points may be reachable that are not listed
 * @param recordedKinds the entry point kinds the index recorded at the commit. Until IDX-2 only {@code MAIN}, so a
 *     path to a GraphQL resolver or a REST handler can't be found, and an empty list says nothing about them
 * @param testsFromAnnotations true when the index recorded no {@code TEST} entry points, so methods with a test
 *     annotation ({@link TestAnnotations}) counted as {@code TEST} entry points instead
 * @param crossCutting present when the symbol is cross-cutting, and then {@code paths} is empty: the symbol applies to
 *     the entry points the marker counts, which are not traced. Also present when the search climbed into a
 *     cross-cutting symbol from below and stopped there, naming the nearest one: the symbol then runs under every
 *     entry point that one wraps, besides the paths listed
 */
public record PathResult(
        List<EntryPath> paths,
        boolean truncated,
        Set<EntryPointKind> recordedKinds,
        boolean testsFromAnnotations,
        Optional<CrossCutting> crossCutting) {
    public PathResult {
        paths = List.copyOf(paths);
        recordedKinds = Set.copyOf(recordedKinds);
    }

    /** Paths that met no cross-cutting symbol. */
    public PathResult(
            List<EntryPath> paths, boolean truncated, Set<EntryPointKind> recordedKinds, boolean testsFromAnnotations) {
        this(paths, truncated, recordedKinds, testsFromAnnotations, Optional.empty());
    }

    /** Paths over entry points of every kind, as an index that records them all. */
    public PathResult(List<EntryPath> paths, boolean truncated) {
        this(paths, truncated, Set.of(EntryPointKind.values()), false);
    }

    /**
     * True when the index recorded no entry point kind but {@code MAIN} (and tests by annotation), so most entry
     * points of a server (GraphQL, REST, filters, background jobs) are missing from the search.
     */
    public boolean onlyMainRecorded() {
        return recordedKinds.stream().allMatch(k -> k == EntryPointKind.MAIN || k == EntryPointKind.TEST);
    }
}
