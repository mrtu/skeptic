package dev.joao.skeptic.ai.replay;

import dev.joao.skeptic.core.InfrastructureException;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reader and writer for replay JSONL files.
 *
 * <p>Format: one JSON record per line, UTF-8, {@code \n} line ends. See {@code contracts/replay-format.md}.
 */
public final class ReplayRecords {

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();

    /**
     * Writes a record to a JSONL file, appending it as a new line.
     *
     * @throws InfrastructureException if the write fails
     */
    public static void write(Path jsonlFile, ReplayRecord record) {
        try {
            Files.createDirectories(jsonlFile.getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(
                    jsonlFile, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                writer.write(MAPPER.writeValueAsString(record));
                writer.write('\n');
            }
        } catch (IOException e) {
            throw new InfrastructureException("Failed to write replay record to " + jsonlFile, e);
        }
    }

    /**
     * Appends a record with its {@code dupIndex} set to the number of earlier records with the same key. The file is
     * locked across the count and the write, so concurrent recorder processes get distinct indexes and whole lines.
     *
     * @return the record as written
     * @throws InfrastructureException if the write fails
     */
    @SuppressWarnings("try") // the lock is held for the block
    public static ReplayRecord append(Path jsonlFile, ReplayRecord record) {
        try {
            Files.createDirectories(jsonlFile.getParent());
            try (FileChannel channel = FileChannel.open(
                            jsonlFile, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
                    FileLock lock = channel.lock()) {
                ByteBuffer existing = ByteBuffer.allocate(Math.toIntExact(channel.size()));
                while (existing.hasRemaining() && channel.read(existing, existing.position()) >= 0) {
                    // read fully
                }
                int count = 0;
                for (String line : new String(existing.array(), StandardCharsets.UTF_8).split("\n", -1)) {
                    if (!line.isBlank()
                            && MAPPER.readValue(line, ReplayRecord.class).key().equals(record.key())) {
                        count++;
                    }
                }
                ReplayRecord written = record.withDupIndex(count);
                byte[] bytes = (MAPPER.writeValueAsString(written) + "\n").getBytes(StandardCharsets.UTF_8);
                ByteBuffer out = ByteBuffer.wrap(bytes);
                long position = channel.size();
                while (out.hasRemaining()) {
                    position += channel.write(out, position);
                }
                return written;
            }
        } catch (IOException e) {
            throw new InfrastructureException("Failed to append replay record to " + jsonlFile, e);
        }
    }

    /**
     * Reads all records from a JSONL file.
     *
     * @throws InfrastructureException if the read fails
     */
    public static List<ReplayRecord> read(Path jsonlFile) {
        if (!Files.exists(jsonlFile)) {
            return List.of();
        }

        try (BufferedReader reader = Files.newBufferedReader(jsonlFile, StandardCharsets.UTF_8)) {
            List<ReplayRecord> records = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank()) {
                    records.add(MAPPER.readValue(line, ReplayRecord.class));
                }
            }
            return records;
        } catch (IOException e) {
            throw new InfrastructureException("Failed to read replay records from " + jsonlFile, e);
        }
    }

    private ReplayRecords() {}
}
