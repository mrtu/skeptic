package dev.joao.skeptic.ai.internal.replay;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.RecordBody;
import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Security tests for the replay shim: verifies that hostile argv (spaces, quotes, newlines, $(), globs, leading -)
 * are hashed as data and never executed.
 *
 * <p>Critical for AI-1's security (sec: true in brief). The shim must treat every argv byte as pure data.
 */
final class ShimHostileArgsTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner processRunner = ProcessRunners.jdk();

    @Test
    void handlesArgvWithSpaces() throws Exception {
        testHostileArg("argument with spaces");
    }

    @Test
    void handlesArgvWithQuotes() throws Exception {
        testHostileArg("arg\"with'quotes");
    }

    @Test
    void handlesArgvWithNewlines() throws Exception {
        testHostileArg("arg\nwith\nnewlines");
    }

    @Test
    void handlesArgvWithCommandSubstitution() throws Exception {
        testHostileArg("$(echo hacked)");
        testHostileArg("`echo hacked`");
    }

    @Test
    void handlesArgvWithGlobs() throws Exception {
        testHostileArg("*.sh");
        testHostileArg("/etc/*");
    }

    @Test
    void handlesArgvWithLeadingDash() throws Exception {
        testHostileArg("-harmful-flag");
    }

    @Test
    void handlesArgvWithDollarVariables() throws Exception {
        testHostileArg("$PATH");
        testHostileArg("${HOME}");
    }

    @Test
    void handlesArgvWithSemicolons() throws Exception {
        testHostileArg("foo; rm -rf /");
    }

    @Test
    void handlesArgvWithPipes() throws Exception {
        testHostileArg("foo | sh");
    }

    @Test
    void handlesArgvWithBackslashes() throws Exception {
        testHostileArg("foo\\nbar");
    }

    @Test
    void missingKeyGivesMissMessage() throws Exception {
        // No record for this key
        Path shimScript = createShim(tempDir, List.of());

        ProcessResult result = processRunner.run(ProcessSpec.of("/bin/sh", shimScript.toString(), "pr", "view", "999")
                .env(Map.of("SKEPTIC_RUN_DIR", tempDir.toString()))
                .build());

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderrText())
                .contains("skeptic: offline run, this call was not recorded at sync: gh pr view 999");

        // Check miss was logged
        Path missesFile = tempDir.resolve("work/tmp/replay-misses.jsonl");
        assertThat(missesFile).exists();
        String missContent = Files.readString(missesFile);
        assertThat(missContent).contains("\"argv\":[\"pr\",\"view\",\"999\"]");
    }

    private void testHostileArg(String hostileArg) throws Exception {
        // Create a record with the hostile argument
        List<String> argv = List.of("pr", "view", hostileArg);
        String key = RecordKey.of("gh", argv, null);

        ReplayRecord record = ReplayRecord.builder()
                .cli("gh")
                .key(key)
                .argv(argv)
                .exit(0)
                .stdout(RecordBody.of("safe output\n".getBytes()))
                .stderr(RecordBody.of("".getBytes()))
                .recordedAt(Instant.parse("2026-12-04T10:00:00Z"))
                .durationMs(100)
                .build();

        Path shimScript = createShim(tempDir, List.of(record));

        // Execute the shim with the hostile argument
        ProcessResult result =
                processRunner.run(ProcessSpec.of("/bin/sh", shimScript.toString(), "pr", "view", hostileArg)
                        .env(Map.of("SKEPTIC_RUN_DIR", tempDir.toString()))
                        .build());

        // The shim should reproduce the recorded output exactly
        assertThat(result.exitCode()).as("exit code for arg: " + hostileArg).isEqualTo(0);
        assertThat(result.stdoutText()).as("stdout for arg: " + hostileArg).isEqualTo("safe output\n");

        // If the hostile arg were executed, we'd see different output or an error
        // The fact that we get "safe output" proves it was hashed as data only
    }

    private Path createShim(Path runDir, List<ReplayRecord> records) throws IOException {
        // Write records to JSONL
        Path replayFile = runDir.resolve("control/replay/gh.jsonl");
        Files.createDirectories(replayFile.getParent());
        for (ReplayRecord record : records) {
            ReplayRecords.write(replayFile, record);
        }

        // Create work/tmp directory for misses
        Files.createDirectories(runDir.resolve("work/tmp"));

        // Read shim template and substitute {{CLI}}
        String shimTemplate = Files.readString(findShimTemplate());
        String shim = shimTemplate.replace("{{CLI}}", "gh");

        // Write shim script
        Path shimScript = runDir.resolve("control/bin/gh");
        Files.createDirectories(shimScript.getParent());
        Files.writeString(shimScript, shim);
        Files.setPosixFilePermissions(shimScript, PosixFilePermissions.fromString("rwxr-xr-x"));

        return shimScript;
    }

    private static Path findShimTemplate() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("modules/ai/src/main/resources/ai/replay/shim.sh");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find shim.sh template");
    }
}
