package dev.joao.skeptic.ai.stream;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Parses stream-json events from a file or stream.
 *
 * <p>Each event carries its byte offset and length. Unknown event types and fields are kept as raw
 * JSON. Bad JSON, truncated lines, and other problems emit {@link ParseProblemEvent} instead of
 * throwing.
 */
public interface StreamParser {

    /**
     * Parse all events from a trace file.
     *
     * @throws IOException if reading fails
     */
    Stream<StreamEvent> parse(Path traceFile) throws IOException;

    /**
     * Parse all events from an input stream.
     *
     * <p>Byte offsets are computed from the stream start. The stream is closed after parsing.
     *
     * @throws IOException if reading fails
     */
    Stream<StreamEvent> parse(InputStream inputStream) throws IOException;
}
