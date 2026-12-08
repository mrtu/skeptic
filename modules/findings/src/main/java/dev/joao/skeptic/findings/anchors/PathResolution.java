package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * What a path written in {@code Where} names. A basename or a path suffix is resolved only within the PR's changed
 * files, and an ambiguous name is reported with its candidates, never guessed.
 */
public sealed interface PathResolution {

    /** Exactly one file matches. */
    record Resolved(RepoPath path) implements PathResolution {}

    /** Several changed files match. Sorted by path, at least two. */
    record Ambiguous(List<RepoPath> candidates) implements PathResolution {
        public Ambiguous {
            candidates = List.copyOf(candidates);
            if (candidates.size() < 2) {
                throw new IllegalArgumentException("an ambiguous path has at least two candidates");
            }
        }
    }

    /** No changed file matches. */
    record Absent() implements PathResolution {}

    /**
     * Resolves {@code written} within {@code changed}. A changed path matches when it equals {@code written} or ends
     * with {@code "/" + written}, so {@code Foo.java} and {@code core/Foo.java} both match {@code src/core/Foo.java}
     * but {@code oo.java} does not. An exact match wins over suffix matches.
     */
    static PathResolution within(String written, Collection<RepoPath> changed) {
        String w = written.startsWith("./") ? written.substring(2) : written;
        TreeSet<RepoPath> matches = new TreeSet<>();
        for (RepoPath p : changed) {
            if (p.value().equals(w)) {
                return new Resolved(p);
            }
            if (p.value().endsWith("/" + w)) {
                matches.add(p);
            }
        }
        if (matches.isEmpty()) {
            return new Absent();
        }
        if (matches.size() == 1) {
            return new Resolved(matches.first());
        }
        return new Ambiguous(List.copyOf(matches));
    }
}
