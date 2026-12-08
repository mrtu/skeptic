package dev.joao.skeptic.core.process;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * The outcome of a finished process.
 *
 * @param exitCode the exit status. A process killed by a signal reports {@code 128 + signal}
 * @param timedOut true when the runner terminated the process because its timeout expired
 * @param truncated true when a captured stream exceeded {@link ProcessSpec#maxOutputBytes()}: the runner stopped
 *     reading and terminated the process and its descendants, and {@code stdout} and {@code stderr} hold only the first
 *     {@code maxOutputBytes} bytes of each. A truncated result never {@link #succeeded()}
 */
public record ProcessResult(
        int exitCode, byte[] stdout, byte[] stderr, Duration elapsed, boolean timedOut, boolean truncated) {
    public ProcessResult {
        stdout = stdout.clone();
        stderr = stderr.clone();
    }

    /** A result whose output was not truncated. */
    public ProcessResult(int exitCode, byte[] stdout, byte[] stderr, Duration elapsed, boolean timedOut) {
        this(exitCode, stdout, stderr, elapsed, timedOut, false);
    }

    public static ProcessResult ok(String stdout) {
        return new ProcessResult(0, stdout.getBytes(StandardCharsets.UTF_8), new byte[0], Duration.ZERO, false);
    }

    public static ProcessResult failed(int exitCode, String stderr) {
        return new ProcessResult(exitCode, new byte[0], stderr.getBytes(StandardCharsets.UTF_8), Duration.ZERO, false);
    }

    public boolean succeeded() {
        return exitCode == 0 && !timedOut && !truncated;
    }

    @Override
    public byte[] stdout() {
        return stdout.clone();
    }

    @Override
    public byte[] stderr() {
        return stderr.clone();
    }

    public String stdoutText() {
        return new String(stdout, StandardCharsets.UTF_8);
    }

    public String stderrText() {
        return new String(stderr, StandardCharsets.UTF_8);
    }
}
