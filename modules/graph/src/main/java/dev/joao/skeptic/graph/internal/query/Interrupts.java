package dev.joao.skeptic.graph.internal.query;

import java.util.concurrent.CancellationException;

/**
 * Lets a long search stop when its thread is interrupted, as the MCP runner interrupts a tool call that ran past its
 * timeout, so the search gives back its read connection instead of holding it to the end (APP4-1).
 */
public final class Interrupts {
    private Interrupts() {}

    /** Throws when the current thread was interrupted, keeping its interrupt status. */
    public static void check() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("The code query was interrupted");
        }
    }
}
