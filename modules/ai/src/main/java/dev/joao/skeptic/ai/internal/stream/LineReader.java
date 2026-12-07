package dev.joao.skeptic.ai.internal.stream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * Reads lines as raw bytes, holding at most {@code maxLineBytes} of any one line (security review of AI-3, A2). A
 * longer line is skipped to its end: only its first bytes are kept, and its full length is still counted, so
 * offsets stay right. A line ends at {@code \n}, {@code \r\n} or a lone {@code \r}.
 */
public final class LineReader {
    /** The default cap: no real stream-json line comes near it. */
    public static final int DEFAULT_MAX_LINE_BYTES = 32 * 1024 * 1024;

    private final InputStream input;
    private final int maxLineBytes;
    private final byte[] buffer = new byte[8192];
    private int position;
    private int limit;

    /**
     * One line: its bytes without the terminator (at most the cap, a truncated line keeps its first bytes), its
     * full length in the stream with the terminator, whether it was longer than the cap, and whether it ended
     * with a newline (false for a last line with none).
     */
    public static final class Line {
        private final byte[] bytes;
        private final long length;
        private final boolean truncated;
        private final boolean terminated;

        Line(byte[] bytes, long length, boolean truncated, boolean terminated) {
            this.bytes = bytes;
            this.length = length;
            this.truncated = truncated;
            this.terminated = terminated;
        }

        /** A copy of the kept bytes. */
        public byte[] bytes() {
            return bytes.clone();
        }

        public long length() {
            return length;
        }

        public boolean truncated() {
            return truncated;
        }

        public boolean terminated() {
            return terminated;
        }
    }

    public LineReader(InputStream input, int maxLineBytes) {
        if (maxLineBytes < 1) {
            throw new IllegalArgumentException("maxLineBytes must be positive");
        }
        this.input = input;
        this.maxLineBytes = maxLineBytes;
    }

    /** The next line, or empty at the end of the stream. */
    public Optional<Line> next() throws IOException {
        ByteArrayOutputStream kept = new ByteArrayOutputStream();
        long length = 0;
        boolean truncated = false;
        while (true) {
            int b = read();
            if (b == -1) {
                if (length == 0) {
                    return Optional.empty();
                }
                return Optional.of(new Line(kept.toByteArray(), length, truncated, false));
            }
            length++;
            if (b == '\n') {
                return Optional.of(new Line(kept.toByteArray(), length, truncated, true));
            }
            if (b == '\r') {
                int after = read();
                if (after == '\n') {
                    length++;
                } else if (after != -1) {
                    // A lone CR: the byte after it starts the next line, and read() just put it at position - 1
                    position--;
                }
                return Optional.of(new Line(kept.toByteArray(), length, truncated, true));
            }
            if (kept.size() < maxLineBytes) {
                kept.write(b);
            } else {
                truncated = true;
            }
        }
    }

    private int read() throws IOException {
        if (position == limit) {
            int n = input.read(buffer, 0, buffer.length);
            if (n <= 0) {
                return -1;
            }
            position = 0;
            limit = n;
        }
        return buffer[position++] & 0xff;
    }
}
