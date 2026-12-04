package dev.joao.skeptic.ai.stream;

import dev.joao.skeptic.ai.internal.stream.StreamParserImpl;

/** Factory for stream parsers. */
public final class StreamParsers {
    private StreamParsers() {}

    /** Create a new stream parser. */
    public static StreamParser create() {
        return new StreamParserImpl();
    }
}
