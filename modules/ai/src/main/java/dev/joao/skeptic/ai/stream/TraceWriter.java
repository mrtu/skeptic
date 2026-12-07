package dev.joao.skeptic.ai.stream;

import java.io.IOException;
import java.util.List;

/**
 * Writes stream-json lines to a trace file and indexes them.
 *
 * <p>The index records (offset, length, type) for each line so the UI can seek. It lives in memory only: the
 * caller persists it (the runner returns it in its outcome). A line is indexed only after all its bytes were
 * written, so a failed write leaves no entry, and each line's offset is the file's real size before it.
 */
public interface TraceWriter extends AutoCloseable {

    /**
     * Append one raw line to the trace, byte for byte, followed by {@code \n}.
     *
     * @param line the line's bytes without the trailing newline, as {@code claude} wrote them. They need not be
     *     valid UTF-8
     * @return the index entry of the line
     * @throws IOException if writing fails. The line is then not indexed
     */
    IndexEntry append(byte[] line) throws IOException;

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
