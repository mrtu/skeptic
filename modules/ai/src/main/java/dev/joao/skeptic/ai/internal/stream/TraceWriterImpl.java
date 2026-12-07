package dev.joao.skeptic.ai.internal.stream;

import dev.joao.skeptic.ai.stream.TraceWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Writes trace lines as raw bytes, then indexes them (security review of AI-3, A7). */
public final class TraceWriterImpl implements TraceWriter {
    private final FileChannel channel;
    private final List<IndexEntry> indexEntries = new ArrayList<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public TraceWriterImpl(Path traceFile) throws IOException {
        this(FileChannel.open(
                traceFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND));
    }

    /** A writer over an open channel in append mode, for tests that make writes fail. */
    public TraceWriterImpl(FileChannel channel) {
        this.channel = channel;
    }

    @Override
    public IndexEntry append(byte[] line) throws IOException {
        // The real size, not a running count, so a line after a failed partial write still gets the right offset
        long offset = channel.size();
        ByteBuffer buffer = ByteBuffer.allocate(line.length + 1);
        buffer.put(line).put((byte) '\n').flip();
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }
        String type = "";
        String subtype = "";
        try {
            JsonNode json = objectMapper.readTree(line);
            type = json.path("type").asString("");
            subtype = json.path("subtype").asString("");
        } catch (RuntimeException e) {
            // Not JSON, or an odd shape: still written, indexed with an empty type
        }
        IndexEntry entry = new IndexEntry(
                offset, line.length + 1, type, subtype.isEmpty() ? Optional.empty() : Optional.of(subtype));
        indexEntries.add(entry);
        return entry;
    }

    @Override
    public List<IndexEntry> index() {
        return List.copyOf(indexEntries);
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
