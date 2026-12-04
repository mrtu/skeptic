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
}
