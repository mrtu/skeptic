package dev.joao.skeptic.cli.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for large output and timeout handling with small local commands only. */
final class JdkProcessRunnerOutputTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner runner = new JdkProcessRunner();

    @Test
    void captureLargeOutput() {
        // Generate ~100KB of output
        ProcessResult result = runner.run(ProcessSpec.of("sh", "-c", "head -c 100000 /dev/zero | tr '\\0' 'x'")
                .in(tempDir)
                .timeout(Duration.ofSeconds(5))
                .build());

        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout().length).isGreaterThan(90000);
    }

    @Test
    void redirectLargeOutputToFile() throws Exception {
        Path outputFile = tempDir.resolve("large.txt");

        ProcessResult result = runner.run(ProcessSpec.of("sh", "-c", "head -c 100000 /dev/zero | tr '\\0' 'y'")
                .in(tempDir)
                .stdoutToFile(outputFile)
                .timeout(Duration.ofSeconds(5))
                .build());

        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout()).isEmpty();
        assertThat(Files.size(outputFile)).isGreaterThan(90000);
    }

    @Test
    void timeoutKillsProcess() {
        ProcessResult result = runner.run(ProcessSpec.of("sleep", "60")
                .in(tempDir)
                .timeout(Duration.ofMillis(300))
                .build());

        assertThat(result.timedOut()).isTrue();
        assertThat(result.succeeded()).isFalse();
    }

    @Test
    void timeoutWorksWithOutput() {
        // A command that produces output but takes too long
        ProcessResult result = runner.run(ProcessSpec.of("sh", "-c", "echo start; sleep 60; echo end")
                .in(tempDir)
                .timeout(Duration.ofMillis(300))
                .build());

        assertThat(result.timedOut()).isTrue();
        assertThat(result.stdoutText()).contains("start");
    }

    @Test
    void concurrentStdoutAndStderr() {
        // Finding: Sequential reading of stdout then stderr could deadlock if stderr fills buffer
        // This test writes 1 MB to both stdout and stderr to ensure concurrent reading works
        ProcessResult result = runner.run(ProcessSpec.of(
                        "sh",
                        "-c",
                        "head -c 1000000 /dev/zero | tr '\\0' 'o' & head -c 1000000 /dev/zero | tr '\\0' 'e' >&2; wait")
                .in(tempDir)
                .timeout(Duration.ofSeconds(10))
                .build());

        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout().length).isGreaterThan(900000);
        assertThat(result.stderr().length).isGreaterThan(900000);
    }

    @Test
    void timeoutDuringLargeOutput() {
        // Finding: Timeout must fire even while reads are blocked
        // This test produces continuous output but takes too long
        ProcessResult result =
                runner.run(ProcessSpec.of("sh", "-c", "for i in $(seq 1 100); do echo line $i; sleep 0.1; done")
                        .in(tempDir)
                        .timeout(Duration.ofMillis(500))
                        .build());

        assertThat(result.timedOut()).isTrue();
        // Should have captured some output before timeout
        assertThat(result.stdoutText()).isNotEmpty();
    }

    @Test
    void endlessOutputIsCutAtTheCapLongBeforeTheTimeout() {
        // yes never stops on its own: only the cap can end this run, since the timeout is far away
        ProcessResult result = runner.run(ProcessSpec.of("yes")
                .in(tempDir)
                .maxOutputBytes(4096)
                .timeout(Duration.ofHours(1))
                .build());

        assertThat(result.truncated()).isTrue();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.stdout()).hasSize(4096);
        assertThat(result.stdoutText()).startsWith("y\ny\n");
        assertThat(result.succeeded()).isFalse();
    }

    @Test
    void truncationTerminatesTheWholeProcessTree() throws Exception {
        Path pidFile = tempDir.resolve("child.pid");
        // The shell's child writes the output, so the shell itself must not be the only process killed. The child
        // records its pid before it writes anything, then becomes yes
        ProcessResult result = runner.run(ProcessSpec.of("sh", "-c", "sh -c 'echo $$ > child.pid; exec yes' & wait")
                .in(tempDir)
                .maxOutputBytes(1024)
                .timeout(Duration.ofHours(1))
                .build());

        assertThat(result.truncated()).isTrue();
        long child = Long.parseLong(Files.readString(pidFile).strip());
        // Waits for the child's exit, which only happens if the runner killed it
        ProcessHandle.of(child).ifPresent(h -> h.onExit().join());
        assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive)).isNotEqualTo(java.util.Optional.of(true));
    }

    @Test
    void endlessStderrIsCappedToo() {
        ProcessResult result = runner.run(ProcessSpec.of("sh", "-c", "printf ok; yes >&2")
                .in(tempDir)
                .maxOutputBytes(2048)
                .timeout(Duration.ofHours(1))
                .build());

        assertThat(result.truncated()).isTrue();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.stderr()).hasSize(2048);
        assertThat(result.stdoutText()).isEqualTo("ok");
    }

    @Test
    void stdoutRedirectedToAFileIsCappedAtTheFileCap() throws Exception {
        // `yes` writes for ever: without a cap the file grows until the timeout
        Path file = tempDir.resolve("yes.txt");
        ProcessResult result = runner.run(ProcessSpec.of("yes")
                .in(tempDir)
                .stdoutToFile(file)
                .maxFileBytes(10_000)
                .timeout(Duration.ofMinutes(1))
                .build());

        assertThat(result.truncated()).isTrue();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.stdout()).isEmpty();
        assertThat(Files.size(file)).isEqualTo(10_000);
        assertThat(Files.readString(file)).startsWith("y\ny\n");
    }

    @Test
    void aFileOfExactlyTheCapIsNotTruncated() throws Exception {
        Path file = tempDir.resolve("exact.txt");
        ProcessResult result = runner.run(ProcessSpec.of("printf", "12345")
                .in(tempDir)
                .stdoutToFile(file)
                .maxFileBytes(5)
                .maxOutputBytes(1)
                .build());

        assertThat(result.truncated()).isFalse();
        assertThat(result.succeeded()).isTrue();
        assertThat(Files.readString(file)).isEqualTo("12345");
    }

    @Test
    void theFileReplacesWhatWasThere() throws Exception {
        Path file = tempDir.resolve("old.txt");
        Files.writeString(file, "an older and longer content");
        ProcessResult result = runner.run(
                ProcessSpec.of("printf", "new").in(tempDir).stdoutToFile(file).build());

        assertThat(result.succeeded()).isTrue();
        assertThat(Files.readString(file)).isEqualTo("new");
    }

    @Test
    void theFileCapDefaultsTo1GiB() {
        assertThat(ProcessSpec.of("printf", "x").build().maxFileBytes()).isEqualTo(1L << 30);
    }

    @Test
    void largeStdinIsWrittenWhileOutputIsRead() {
        // 1 MB in and out: writing all of stdin before reading stdout would fill both pipes and deadlock
        byte[] input = "z".repeat(1_000_000).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ProcessResult result = runner.run(ProcessSpec.of("cat")
                .in(tempDir)
                .stdin(input)
                .timeout(Duration.ofHours(1))
                .build());

        assertThat(result.succeeded()).isTrue();
        assertThat(result.stdout()).hasSize(1_000_000);
    }
}
