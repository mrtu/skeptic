package dev.joao.skeptic.workflows.sync;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that the recorder refuses write operations and records them as refused without executing
 * the real CLI.
 */
final class RecorderRefusalTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner processRunner = ProcessRunners.jdk();
    private final Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void refusesPrMerge() throws Exception {
        Path invocationLog = tempDir.resolve("invocations.txt");
        Path replayDir = tempDir.resolve("replay");
        Files.createDirectories(replayDir);

        Path fakeGh = createFakeGh(invocationLog);

        int exitCode = RecorderLauncher.run(
                new String[] {
                    "--cli",
                    "gh",
                    "--real-path",
                    fakeGh.toString(),
                    "--replay-dir",
                    replayDir.toString(),
                    "--",
                    "pr",
                    "merge",
                    "101"
                },
                clock,
                processRunner,
                new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(),
                new ByteArrayOutputStream());

        assertThat(exitCode).isEqualTo(1);

        // The fake gh should not have been called
        assertThat(invocationLog).doesNotExist();

        // The refusal should be recorded
        Path ghJsonl = replayDir.resolve("gh.jsonl");
        assertThat(ghJsonl).exists();

        List<ReplayRecord> records = ReplayRecords.read(ghJsonl);
        assertThat(records).hasSize(1);

        ReplayRecord record = records.getFirst();
        assertThat(record.isRefused()).isTrue();
        assertThat(new String(record.stderr().bytes(), UTF_8)).contains("refused");
    }

    @Test
    void refusesApiPost() throws Exception {
        Path invocationLog = tempDir.resolve("invocations.txt");
        Path replayDir = tempDir.resolve("replay");
        Files.createDirectories(replayDir);

        Path fakeGh = createFakeGh(invocationLog);

        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode = RecorderLauncher.run(
                new String[] {
                    "--cli",
                    "gh",
                    "--real-path",
                    fakeGh.toString(),
                    "--replay-dir",
                    replayDir.toString(),
                    "--",
                    "api",
                    "-X",
                    "POST",
                    "repos/o/r/issues"
                },
                clock,
                processRunner,
                new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(),
                stderr);

        assertThat(exitCode).isEqualTo(1);
        assertThat(stderr.toString(UTF_8)).contains("refused");

        // The fake gh should not have been called
        assertThat(invocationLog).doesNotExist();

        // The refusal should be recorded
        Path ghJsonl = replayDir.resolve("gh.jsonl");
        List<ReplayRecord> records = ReplayRecords.read(ghJsonl);
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().isRefused()).isTrue();
    }

    @Test
    void refusesPrReviewApprove() throws Exception {
        Path invocationLog = tempDir.resolve("invocations.txt");
        Path replayDir = tempDir.resolve("replay");
        Files.createDirectories(replayDir);

        Path fakeGh = createFakeGh(invocationLog);

        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exitCode = RecorderLauncher.run(
                new String[] {
                    "--cli",
                    "gh",
                    "--real-path",
                    fakeGh.toString(),
                    "--replay-dir",
                    replayDir.toString(),
                    "--",
                    "pr",
                    "review",
                    "--approve",
                    "101"
                },
                clock,
                processRunner,
                new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(),
                stderr);

        assertThat(exitCode).isEqualTo(1);
        assertThat(stderr.toString(UTF_8)).contains("refused");

        // The fake gh should not have been called
        assertThat(invocationLog).doesNotExist();

        // The refusal should be recorded
        Path ghJsonl = replayDir.resolve("gh.jsonl");
        List<ReplayRecord> records = ReplayRecords.read(ghJsonl);
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().isRefused()).isTrue();
    }

    private Path createFakeGh(Path invocationLog) throws Exception {
        Path fakeGh = tempDir.resolve("fake-gh");

        // This fake gh logs every call. If it's called at all for a refused operation, the test fails.
        String script = String.format("""
                #!/bin/sh
                echo "CALLED: $*" >> "%s"
                echo "fake-gh: should not be called for write operations"
                exit 1
                """, invocationLog);

        Files.writeString(fakeGh, script);
        Files.setPosixFilePermissions(fakeGh, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));

        return fakeGh;
    }
}
