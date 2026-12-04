package dev.joao.skeptic.ai.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class TraceWriterTest {

    @TempDir
    Path dir;

    @Test
    void indexSlicesReproduceEachLineByteForByteAcrossReopen() throws Exception {
        Path trace = dir.resolve("trace.jsonl");
        List<String> first = List.of(
                "{\"type\":\"system\",\"subtype\":\"init\",\"cwd\":\"/r\"}",
                "{\"type\":\"assistant\",\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"€ café 日本\"}]}}");
        List<String> second = List.of("not json at all", "{\"type\":\"result\",\"subtype\":\"success\"}");

        List<TraceWriter.IndexEntry> firstIndex;
        try (TraceWriter writer = TraceWriters.create(trace)) {
            for (String line : first) {
                writer.append(line);
            }
            firstIndex = writer.index();
        }
        List<TraceWriter.IndexEntry> secondIndex;
        try (TraceWriter writer = TraceWriters.create(trace)) {
            for (String line : second) {
                writer.append(line);
            }
            secondIndex = writer.index();
        }

        byte[] bytes = Files.readAllBytes(trace);
        assertThat(slice(bytes, firstIndex.get(0))).isEqualTo(first.get(0) + "\n");
        assertThat(slice(bytes, firstIndex.get(1))).isEqualTo(first.get(1) + "\n");
        assertThat(slice(bytes, secondIndex.get(0))).isEqualTo(second.get(0) + "\n");
        assertThat(slice(bytes, secondIndex.get(1))).isEqualTo(second.get(1) + "\n");
        assertThat(firstIndex.get(0).type()).isEqualTo("system");
        assertThat(firstIndex.get(0).subtype()).isEqualTo(Optional.of("init"));
        assertThat(firstIndex.get(1).subtype()).isEmpty();
        assertThat(secondIndex.get(0).type()).isEmpty();
        assertThat(secondIndex.get(1).offset() + secondIndex.get(1).length()).isEqualTo(bytes.length);
    }

    private static String slice(byte[] bytes, TraceWriter.IndexEntry entry) {
        return new String(
                Arrays.copyOfRange(bytes, (int) entry.offset(), (int) entry.offset() + entry.length()),
                StandardCharsets.UTF_8);
    }
}
