package dev.joao.skeptic.ai.stream;

import java.io.IOException;
import java.util.List;

/**
 * Writes stream-json events to a trace file with an index.
 *
 * <p>The index records (offset, length, type) for each event so the UI can seek.
 */
public interface TraceWriter extends AutoCloseable {

    /**
     * Append a raw JSON line to the trace.
     *
     * @param line the JSON line without trailing newline
     * @throws IOException if writing fails
     */
    void append(String line) throws IOException;

    /**
     * Get the index built so far.
     *
     * @return list of index entries in order
     */
    List<IndexEntry> index();

    /** Flush and close the writer. */
    @Override
    void close() throws IOException;

    /** An index entry for one event. */
    record IndexEntry(long offset, int length, String type, java.util.Optional<String> subtype) {}
}
