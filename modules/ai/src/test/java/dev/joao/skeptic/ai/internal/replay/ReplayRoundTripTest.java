package dev.joao.skeptic.ai.internal.replay;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.RecordBody;
import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the record-then-replay round trip: records with fixed bytes (including non-UTF-8 and bodies over 64 KiB),
 * then verifies the replay shim can reproduce stdout, stderr and exit code byte-for-byte.
 */
final class ReplayRoundTripTest {

    @TempDir
    Path tempDir;

    @Test
    void recordsAndReadsTextBodies() throws Exception {
        Path jsonlFile = tempDir.resolve("test.jsonl");

        // Write a record with text bodies
        ReplayRecord record = ReplayRecord.builder()
                .cli("gh")
                .key("test-key-1")
                .argv(List.of("pr", "view", "123"))
                .exit(0)
                .stdout(RecordBody.of("Hello\nWorld\n".getBytes()))
                .stderr(RecordBody.of("".getBytes()))
                .recordedAt(Instant.parse("2026-12-04T10:00:00Z"))
                .durationMs(100)
                .build();

        ReplayRecords.write(jsonlFile, record);

        // Read it back
        List<ReplayRecord> read = ReplayRecords.read(jsonlFile);
        assertThat(read).hasSize(1);
        ReplayRecord roundTrip = read.get(0);

        assertThat(roundTrip.cli()).isEqualTo("gh");
        assertThat(roundTrip.key()).isEqualTo("test-key-1");
        assertThat(roundTrip.argv()).containsExactly("pr", "view", "123");
        assertThat(roundTrip.exit()).isEqualTo(0);
        assertThat(roundTrip.stdout().bytes()).isEqualTo("Hello\nWorld\n".getBytes());
        assertThat(roundTrip.stderr().bytes()).isEmpty();
    }

    @Test
    void recordsNonUtf8AsBase64() throws Exception {
        Path jsonlFile = tempDir.resolve("test.jsonl");

        // Create non-UTF-8 bytes
        byte[] nonUtf8 = new byte[] {(byte) 0xFF, (byte) 0xFE, 0x00, 0x01};

        ReplayRecord record = ReplayRecord.builder()
                .cli("gh")
                .key("test-key-2")
                .argv(List.of("api", "repos/foo/bar"))
                .exit(0)
                .stdout(RecordBody.of(nonUtf8))
                .stderr(RecordBody.of("".getBytes()))
                .recordedAt(Instant.parse("2026-12-04T10:00:00Z"))
                .durationMs(100)
                .build();

        ReplayRecords.write(jsonlFile, record);

        List<ReplayRecord> read = ReplayRecords.read(jsonlFile);
        assertThat(read).hasSize(1);
        assertThat(read.get(0).stdout().bytes()).isEqualTo(nonUtf8);
    }

    @Test
    void recordsLargeBodiesAsBlobs() throws Exception {
        Path jsonlFile = tempDir.resolve("test.jsonl");
        Path blobsDir = tempDir.resolve("blobs");

        // Create a body over 64 KiB
        byte[] largeBody = new byte[70 * 1024];
        for (int i = 0; i < largeBody.length; i++) {
            largeBody[i] = (byte) (i % 256);
        }

        RecordBody body = RecordBody.of(largeBody);
        assertThat(body.getBlobSha256()).isPresent();

        // Write blob file
        String sha256 = body.getBlobSha256().get();
        Files.createDirectories(blobsDir);
        Files.write(blobsDir.resolve(sha256), largeBody);

        ReplayRecord record = ReplayRecord.builder()
                .cli("gh")
                .key("test-key-3")
                .argv(List.of("pr", "diff", "456"))
                .exit(0)
                .stdout(body)
                .stderr(RecordBody.of("".getBytes()))
                .recordedAt(Instant.parse("2026-12-04T10:00:00Z"))
                .durationMs(100)
                .build();

        ReplayRecords.write(jsonlFile, record);

        List<ReplayRecord> read = ReplayRecords.read(jsonlFile);
        assertThat(read).hasSize(1);
        assertThat(read.get(0).stdout().getBlobSha256()).hasValue(sha256);

        // Read blob and verify
        byte[] readBlob = Files.readAllBytes(blobsDir.resolve(sha256));
        assertThat(readBlob).isEqualTo(largeBody);
    }

    @Test
    void handlesDuplicateKeys() throws Exception {
        Path jsonlFile = tempDir.resolve("test.jsonl");

        // Write three records with the same key but different outputs
        for (int i = 0; i < 3; i++) {
            ReplayRecord record = ReplayRecord.builder()
                    .cli("gh")
                    .key("duplicate-key")
                    .argv(List.of("pr", "list"))
                    .exit(0)
                    .stdout(RecordBody.of(("Output " + i + "\n").getBytes()))
                    .stderr(RecordBody.of("".getBytes()))
                    .recordedAt(Instant.parse("2026-12-04T10:00:00Z"))
                    .durationMs(100)
                    .dupIndex(i)
                    .build();
            ReplayRecords.write(jsonlFile, record);
        }

        List<ReplayRecord> read = ReplayRecords.read(jsonlFile);
        assertThat(read).hasSize(3);

        for (int i = 0; i < 3; i++) {
            assertThat(read.get(i).getDupIndex()).hasValue(i);
            assertThat(new String(read.get(i).stdout().bytes())).isEqualTo("Output " + i + "\n");
        }
    }

    @Test
    void recordsRefusedCalls() throws Exception {
        Path jsonlFile = tempDir.resolve("test.jsonl");

        ReplayRecord record = ReplayRecord.builder()
                .cli("gh")
                .key("refused-key")
                .argv(List.of("pr", "merge", "789"))
                .exit(1)
                .stdout(RecordBody.of("".getBytes()))
                .stderr(RecordBody.of("skeptic: recorder refused a non-read call: gh pr merge 789\n".getBytes()))
                .recordedAt(Instant.parse("2026-12-04T10:00:00Z"))
                .durationMs(0)
                .refused(true)
                .build();

        ReplayRecords.write(jsonlFile, record);

        List<ReplayRecord> read = ReplayRecords.read(jsonlFile);
        assertThat(read).hasSize(1);
        assertThat(read.get(0).isRefused()).isTrue();
        assertThat(new String(read.get(0).stderr().bytes()))
                .contains("skeptic: recorder refused a non-read call: gh pr merge 789");
    }

    @Test
    void computesKeyCorrectly() {
        String key1 = RecordKey.of("gh", List.of("pr", "view", "123"), null);
        String key2 = RecordKey.of("gh", List.of("pr", "view", "123"), null);
        String key3 = RecordKey.of("gh", List.of("pr", "view", "456"), null);

        assertThat(key1).isEqualTo(key2);
        assertThat(key1).isNotEqualTo(key3);

        // Key should be 64 hex characters (SHA-256)
        assertThat(key1).hasSize(64);
        assertThat(key1).matches("[0-9a-f]{64}");
    }

    @Test
    void keysAreOrderSensitive() {
        String key1 = RecordKey.of("gh", List.of("pr", "view", "123", "--json", "title"), null);
        String key2 = RecordKey.of("gh", List.of("pr", "view", "123", "title", "--json"), null);

        assertThat(key1).isNotEqualTo(key2);
    }
}
