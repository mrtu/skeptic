package dev.joao.skeptic.ai.stream;

import dev.joao.skeptic.ai.internal.stream.TraceWriterImpl;
import java.io.IOException;
import java.nio.file.Path;

/** Factory for trace writers. */
public final class TraceWriters {
    private TraceWriters() {}

    /**
     * Create a new trace writer that appends to the given file.
     *
     * @param traceFile path to trace file
     * @return a new writer
     * @throws IOException if the file cannot be opened
     */
    public static TraceWriter create(Path traceFile) throws IOException {
        return new TraceWriterImpl(traceFile);
    }
}
