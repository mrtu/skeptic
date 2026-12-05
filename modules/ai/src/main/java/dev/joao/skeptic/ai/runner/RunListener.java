package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.ai.stream.TraceWriter.IndexEntry;

/**
 * Receives progress while a run streams, for SSE later (APP-2). Called from the runner's threads; keep it
 * quick. Exceptions are caught and ignored.
 */
public interface RunListener {
    /** The process started. */
    default void onStarted(long pid) {}

    /**
     * One parsed event, after its line was written to the trace. The event's own offset is within its line;
     * {@code entry} has its offset in {@code trace.jsonl}.
     */
    default void onEvent(StreamEvent event, IndexEntry entry) {}

    /** A connection reached the canary port. */
    default void onCanaryHit(RunOutcome.CanaryHit hit) {}

    /** Ignores everything. */
    static RunListener none() {
        return new RunListener() {};
    }
}
