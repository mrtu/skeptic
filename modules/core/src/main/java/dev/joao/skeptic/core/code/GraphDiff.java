package dev.joao.skeptic.core.code;

import java.util.Set;

/** Call graph edges present at head and not at base, and the reverse. */
public record GraphDiff(Set<Edge> added, Set<Edge> removed) {
    public GraphDiff {
        added = Set.copyOf(added);
        removed = Set.copyOf(removed);
    }
}
