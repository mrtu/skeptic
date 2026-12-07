package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Behaviour every {@link ProcessRunner} must have. The commands are standard POSIX tools, so the real
 * runner runs them as they are and a fake scripts the same answers in {@link #runner()}.
 */
public abstract class ProcessRunnerContract {
    @TempDir
    protected Path dir;

    /**
     * The runner under test. It must handle these commands as a POSIX system would: {@code printf hello},
     * {@code sh -c "printf out; printf err >&2; exit 3"}, {@code pwd}, {@code sh -c "printf %s \"$SKEPTIC_X\""},
     * {@code cat} (echoes stdin), {@code sleep 30}, and fail to start {@code /nonexistent/tool}.
     */
    protected abstract ProcessRunner runner();

    /** False for a fake whose started processes have already finished, so stdin cannot be interactive. */
    protected boolean supportsOpenStdin() {
        return true;
    }

    @Test
    void capturesStdoutAndExitCode() {
        ProcessResult r = runner().run(ProcessSpec.of("printf", "hello").in(dir).build());
        assertThat(r.exitCode()).isZero();
        assertThat(r.stdoutText()).isEqualTo("hello");
        assertThat(r.succeeded()).isTrue();
    }

    @Test
    void keepsStderrSeparateAndReportsFailure() {
        ProcessResult r = runner().run(ProcessSpec.of("sh", "-c", "printf out; printf err >&2; exit 3")
                .in(dir)
                .build());
        assertThat(r.exitCode()).isEqualTo(3);
        assertThat(r.stdoutText()).isEqualTo("out");
        assertThat(r.stderrText()).isEqualTo("err");
        assertThat(r.succeeded()).isFalse();
    }

    @Test
    void runsInTheWorkingDirectory() throws Exception {
        ProcessResult r = runner().run(ProcessSpec.of("pwd").in(dir).build());
        assertThat(Path.of(r.stdoutText().strip()).toRealPath()).isEqualTo(dir.toRealPath());
    }

    @Test
    void passesEnvironment() {
        ProcessResult r = runner().run(ProcessSpec.of("sh", "-c", "printf %s \"$SKEPTIC_X\"")
                .in(dir)
                .env(Map.of("SKEPTIC_X", "42"))
                .build());
        assertThat(r.stdoutText()).isEqualTo("42");
    }

    @Test
    void writesStdin() {
        ProcessResult r = runner().run(ProcessSpec.of("cat")
                .in(dir)
                .stdin("piped".getBytes(StandardCharsets.UTF_8))
                .build());
        assertThat(r.stdoutText()).isEqualTo("piped");
    }

    @Test
    void timesOut() {
        ProcessResult r = runner().run(ProcessSpec.of("sleep", "30")
                .in(dir)
                .timeout(Duration.ofMillis(300))
                .build());
        assertThat(r.timedOut()).isTrue();
        assertThat(r.succeeded()).isFalse();
    }

    @Test
    void missingExecutableIsAnInfrastructureFault() {
        assertThatThrownBy(() ->
                        runner().run(ProcessSpec.of("/nonexistent/tool").in(dir).build()))
                .isInstanceOf(InfrastructureException.class);
    }

    @Test
    void startedProcessStreamsOutput() throws Exception {
        Files.writeString(dir.resolve("f"), "x");
        RunningProcess p =
                runner().start(ProcessSpec.of("printf", "hello").in(dir).build());
        String out = new String(p.stdout().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).isZero();
        assertThat(out).isEqualTo("hello");
        assertThat(p.isAlive()).isFalse();
    }

    @Test
    void cleanEnvironmentUsesOnlyProvidedVars() {
        // HOME, not PATH: sh sets a default PATH itself when the environment has none
        ProcessResult r = runner().run(ProcessSpec.of("sh", "-c", "printf %s \"$SKEPTIC_X:$HOME\"")
                .in(dir)
                .env(Map.of("SKEPTIC_X", "value"))
                .cleanEnvironment()
                .build());
        assertThat(r.stdoutText()).isEqualTo("value:");
    }

    @Test
    void terminateKillsProcess() throws Exception {
        RunningProcess p = runner().start(ProcessSpec.of("sleep", "30").in(dir).build());
        assertThat(p.isAlive()).isTrue();
        p.terminate(Duration.ofMillis(500));
        assertThat(p.isAlive()).isFalse();
    }

    @Test
    void stdinIsClosedByDefault() throws Exception {
        // cat with no stdin should exit immediately with no output
        RunningProcess p = runner().start(ProcessSpec.of("cat").in(dir).build());
        int exitCode = p.waitFor(Duration.ofSeconds(2)).orElse(-1);
        assertThat(exitCode).isZero();
        String out = new String(p.stdout().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(out).isEmpty();
    }

    @Test
    void stdinFromSpecReachesStartedProcess() throws Exception {
        // Without stdin bytes or openStdin, stdin is closed at once
        RunningProcess p = runner().start(ProcessSpec.of("cat")
                .in(dir)
                .stdin("stream test".getBytes(StandardCharsets.UTF_8))
                .build());
        String out = new String(p.stdout().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).isZero();
        assertThat(out).isEqualTo("stream test");
    }

    @Test
    void openStdinAllowsRequestAndResponse() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(supportsOpenStdin(), "runner returns finished processes");
        // A long-lived process such as git cat-file --batch: write a request, read its answer, repeat
        RunningProcess p =
                runner().start(ProcessSpec.of("cat").in(dir).openStdin().build());
        var out = p.stdout();
        for (String request : new String[] {"first\n", "second\n"}) {
            p.stdin().write(request.getBytes(StandardCharsets.UTF_8));
            p.stdin().flush();
            byte[] answer = out.readNBytes(request.length());
            assertThat(new String(answer, StandardCharsets.UTF_8)).isEqualTo(request);
        }
        p.stdin().close();
        assertThat(p.waitFor()).isZero();
    }

    @Test
    void outputCanBeRedirectedToFile() throws Exception {
        Path outFile = dir.resolve("output.txt");
        ProcessResult r = runner().run(ProcessSpec.of("printf", "file output")
                .in(dir)
                .stdoutToFile(outFile)
                .build());
        assertThat(r.exitCode()).isZero();
        // Output should be in file, not captured
        assertThat(r.stdoutText()).isEmpty();
        assertThat(Files.readString(outFile)).isEqualTo("file output");
    }

    @Test
    void outputIsCappedByDefaultAt64MiB() {
        assertThat(ProcessSpec.of("printf", "hello").build().maxOutputBytes()).isEqualTo(64L * 1024 * 1024);
        assertThat(ProcessSpec.DEFAULT_MAX_OUTPUT_BYTES).isEqualTo(64L * 1024 * 1024);
    }

    @Test
    void stdoutPastTheCapIsTruncated() {
        ProcessResult r = runner().run(ProcessSpec.of("printf", "hello")
                .in(dir)
                .maxOutputBytes(3)
                .build());
        assertThat(r.truncated()).isTrue();
        assertThat(r.stdoutText()).isEqualTo("hel");
        assertThat(r.timedOut()).isFalse();
        assertThat(r.succeeded()).isFalse();
    }

    @Test
    void aTruncatedResultNeverSucceeds() {
        // even when the process managed to exit 0 before the runner killed it
        ProcessResult r = new ProcessResult(0, new byte[0], new byte[0], Duration.ZERO, false, true);
        assertThat(r.succeeded()).isFalse();
        assertThat(new ProcessResult(0, new byte[0], new byte[0], Duration.ZERO, false).truncated())
                .isFalse();
    }

    @Test
    void outputOfExactlyTheCapIsNotTruncated() {
        ProcessResult r = runner().run(ProcessSpec.of("printf", "hello")
                .in(dir)
                .maxOutputBytes(5)
                .build());
        assertThat(r.truncated()).isFalse();
        assertThat(r.stdoutText()).isEqualTo("hello");
        assertThat(r.succeeded()).isTrue();
    }

    @Test
    void stderrIsCappedToo() {
        ProcessResult r = runner().run(ProcessSpec.of("sh", "-c", "printf out; printf err >&2; exit 3")
                .in(dir)
                .maxOutputBytes(2)
                .build());
        assertThat(r.truncated()).isTrue();
        assertThat(r.stdoutText()).isEqualTo("ou");
        assertThat(r.stderrText()).isEqualTo("er");
        assertThat(r.succeeded()).isFalse();
    }

    @Test
    void capMustBePositive() {
        assertThatThrownBy(() ->
                        ProcessSpec.of("printf", "hello").maxOutputBytes(0).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProcessSpec.of("printf", "hello")
                        .maxOutputBytes(ProcessSpec.MAX_OUTPUT_BYTES_LIMIT + 1)
                        .build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ProcessSpec.of("printf", "hello")
                        .maxOutputBytes(ProcessSpec.MAX_OUTPUT_BYTES_LIMIT)
                        .build()
                        .maxOutputBytes())
                .isEqualTo(ProcessSpec.MAX_OUTPUT_BYTES_LIMIT);
    }

    @Test
    void redirectedStdoutIsNotCapped() throws Exception {
        Path outFile = dir.resolve("capped.txt");
        ProcessResult r = runner().run(ProcessSpec.of("printf", "file output")
                .in(dir)
                .stdoutToFile(outFile)
                .maxOutputBytes(4)
                .build());
        assertThat(r.truncated()).isFalse();
        assertThat(Files.readString(outFile)).isEqualTo("file output");
    }
}
