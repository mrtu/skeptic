package dev.joao.skeptic.core.code;

import java.util.List;

/** One shortest path from an entry point down to a symbol. {@code steps} run from the entry point downwards. */
public record EntryPath(EntryPointFact entryPoint, List<CallSite> steps) {
    public EntryPath {
        steps = List.copyOf(steps);
    }
}
