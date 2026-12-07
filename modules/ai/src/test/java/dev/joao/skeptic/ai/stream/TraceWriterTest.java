package dev.joao.skeptic.ai.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.internal.stream.TraceWriterImpl;
import java.nio.channels.FileChannel;
import java.nio.channels.NonWritableChannelException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class TraceWriterTest {

    @TempDir
    Path dir;

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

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
                writer.append(utf8(line));
            }
            firstIndex = writer.index();
        }
        List<TraceWriter.IndexEntry> secondIndex;
        try (TraceWriter writer = TraceWriters.create(trace)) {
            for (String line : second) {
                writer.append(utf8(line));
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

    @Test
    void invalidUtf8IsWrittenAsTheRawBytes() throws Exception {
        // A lone surrogate made the String form throw; the stream's own bytes, even invalid UTF-8, are kept as-is
        Path trace = dir.resolve("trace.jsonl");
        byte[] raw = {'{', '"', 'x', '"', ':', '"', (byte) 0xED, (byte) 0xA0, (byte) 0x80, (byte) 0xFF, '"', '}'};
        TraceWriter.IndexEntry entry;
        try (TraceWriter writer = TraceWriters.create(trace)) {
            entry = writer.append(raw);
        }
        byte[] expected = Arrays.copyOf(raw, raw.length + 1);
        expected[raw.length] = '\n';
        assertThat(Files.readAllBytes(trace)).isEqualTo(expected);
        assertThat(entry.offset()).isZero();
        assertThat(entry.length()).isEqualTo(expected.length);
    }

    @Test
    void aFailedWriteLeavesNoIndexEntry() throws Exception {
        Path trace = dir.resolve("trace.jsonl");
        Files.writeString(trace, "{\"type\":\"system\"}\n");
        // A channel that can't be written: the write fails after the offset is read
        try (TraceWriter writer = new TraceWriterImpl(FileChannel.open(trace, StandardOpenOption.READ))) {
            assertThatThrownBy(() -> writer.append(utf8("{\"type\":\"result\"}")))
                    .isInstanceOf(NonWritableChannelException.class);
            assertThat(writer.index()).isEmpty();
        }
    }

    @Test
    void eachOffsetIsTheFilesRealSizeNotARunningCount() throws Exception {
        // After a partial write the file holds bytes no entry covers; the next entry must start after them
        Path trace = dir.resolve("trace.jsonl");
        try (TraceWriter writer = TraceWriters.create(trace)) {
            writer.append(utf8("{\"type\":\"system\"}"));
            Files.write(trace, utf8("{\"partial"), StandardOpenOption.APPEND);
            TraceWriter.IndexEntry next = writer.append(utf8("{\"type\":\"result\"}"));
            assertThat(next.offset()).isEqualTo("{\"type\":\"system\"}\n{\"partial".length());
            byte[] bytes = Files.readAllBytes(trace);
            assertThat(slice(bytes, next)).isEqualTo("{\"type\":\"result\"}\n");
        }
    }

    private static String slice(byte[] bytes, TraceWriter.IndexEntry entry) {
        return new String(
                Arrays.copyOfRange(bytes, (int) entry.offset(), (int) entry.offset() + entry.length()),
                StandardCharsets.UTF_8);
    }
}
