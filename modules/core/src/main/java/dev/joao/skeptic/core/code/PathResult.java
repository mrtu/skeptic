package dev.joao.skeptic.core.code;

import java.util.List;

/**
 * The entry point paths {@link CodeIntel#searchPaths} found.
 *
 * @param paths one shortest path per reachable entry point
 * @param truncated true when the search stopped at a limit on the symbols it visits or the paths it returns, so
 *     entry points may be reachable that are not listed
 */
public record PathResult(List<EntryPath> paths, boolean truncated) {
    public PathResult {
        paths = List.copyOf(paths);
    }
}
