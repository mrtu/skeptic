package dev.joao.skeptic.ai.internal.stream;

import dev.joao.skeptic.ai.stream.TraceWriter;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Writes trace lines and builds an index. */
public final class TraceWriterImpl implements TraceWriter {
    private final BufferedWriter writer;
    private final List<IndexEntry> indexEntries;
    private final ObjectMapper objectMapper;
    private long currentOffset;

    public TraceWriterImpl(Path traceFile) throws IOException {
        this.writer = Files.newBufferedWriter(traceFile, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        this.indexEntries = new ArrayList<>();
        this.objectMapper = new ObjectMapper();
        this.currentOffset = Files.exists(traceFile) ? Files.size(traceFile) : 0;
    }

    @Override
    public void append(String line) throws IOException {
        // Parse to get type/subtype for index
        String type = "";
        String subtype = "";
        try {
            JsonNode json = objectMapper.readTree(line);
            type = json.path("type").asString("");
            if (json.has("subtype")) {
                subtype = json.path("subtype").asString("");
            }
        } catch (tools.jackson.core.JacksonException e) {
            // If we can't parse, still write the line but use empty type
        }

        byte[] lineBytes = (line + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int length = lineBytes.length;

        indexEntries.add(new IndexEntry(
                currentOffset,
                length,
                type,
                subtype.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(subtype)));

        writer.write(line);
        writer.newLine();
        writer.flush();

        currentOffset += length;
    }

    @Override
    public List<IndexEntry> index() {
        return List.copyOf(indexEntries);
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
