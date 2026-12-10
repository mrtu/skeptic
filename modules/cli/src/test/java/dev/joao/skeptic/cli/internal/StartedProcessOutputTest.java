package dev.joao.skeptic.cli.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A started process's stdout written to a file (WF4-2), and the pipe readers' threads (X-2). A child that writes more
 * than a pipe buffer to a stdout nobody reads blocks for good, and a reader on a virtual thread pins its carrier
 * while it blocks in a read, so enough readers stall every virtual thread of the JVM.
 */
final class StartedProcessOutputTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner runner = new JdkProcessRunner();

    @Test
    void aStartedProcessWritesItsStdoutToTheFileAndNeverBlocksOnAFullPipe() throws Exception {
        Path log = tempDir.resolve("index.log");
        // 200,000 bytes are far more than a pipe holds: unread, the child blocks until it is killed
        RunningProcess process = runner.start(ProcessSpec.of("sh", "-c", "head -c 200000 /dev/zero | tr '\\0' 'x'")
                .in(tempDir)
                .stdoutToFile(log)
                .build());
        try {
            Optional<Integer> exit = process.waitFor(Duration.ofSeconds(30));

            assertThat(exit).as("the child exits by itself").contains(0);
            awaitSize(log, 200_000);
            assertThat(Files.size(log)).isEqualTo(200_000);
            assertThat(process.stdout().read())
                    .as("stdout is in the file, not the pipe")
                    .isEqualTo(-1);
        } finally {
            process.terminate(Duration.ofSeconds(1));
        }
    }

    /**
     * Wave M3b review, smaller: the file was opened before the process was built, so a {@code RuntimeException} there
     * (an environment value with a NUL) left the stream open, and the file truncated for a process that never ran.
     */
    @Test
    void aProcessThatCannotBeBuiltLeavesItsStdoutFileAlone() throws Exception {
        Path log = tempDir.resolve("kept.log");
        Files.writeString(log, "the last run's log");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> runner.start(ProcessSpec.of("true")
                        .in(tempDir)
                        .env(java.util.Map.of("BROKEN", "a\u0000b"))
                        .stdoutToFile(log)
                        .build()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(log).hasContent("the last run's log");
    }

    @Test
    void aStartedProcessKeepsTheFirstMaxFileBytesAndStillRunsToTheEnd() throws Exception {
        Path log = tempDir.resolve("capped.log");
        RunningProcess process = runner.start(ProcessSpec.of("sh", "-c", "head -c 100000 /dev/zero | tr '\\0' 'y'")
                .in(tempDir)
                .stdoutToFile(log)
                .maxFileBytes(1_000)
                .build());
        try {
            assertThat(process.waitFor(Duration.ofSeconds(30))).contains(0);
            awaitSize(log, 1_000);
            Thread.sleep(200);
            assertThat(Files.size(log)).isEqualTo(1_000);
        } finally {
            process.terminate(Duration.ofSeconds(1));
        }
    }

    @Test
    void theFileReplacesWhatWasThereForAStartedProcessToo() throws Exception {
        Path log = tempDir.resolve("old.log");
        Files.writeString(log, "an older and longer content");
        RunningProcess process = runner.start(
                ProcessSpec.of("printf", "new").in(tempDir).stdoutToFile(log).build());
        try {
            assertThat(process.waitFor(Duration.ofSeconds(30))).contains(0);
            awaitContent(log, "new");
            assertThat(Files.readString(log)).isEqualTo("new");
        } finally {
            process.terminate(Duration.ofSeconds(1));
        }
    }

    @Test
    void pipesAreReadOnPlatformThreads() throws Exception {
        AtomicReference<Thread> reader = new AtomicReference<>();
        JdkProcessRunner.CappedReader capped = JdkProcessRunner.CappedReader.start(
                new ByteArrayInputStream(new byte[] {1, 2, 3}) {
                    @Override
                    public synchronized int read(byte[] b, int off, int len) {
                        reader.compareAndSet(null, Thread.currentThread());
                        return super.read(b, off, len);
                    }
                },
                10,
                new CompletableFuture<>());

        assertThat(capped.finish(Optional.of(Duration.ofSeconds(10)))).containsExactly(1, 2, 3);
        assertThat(reader.get()).isNotNull();
        assertThat(reader.get().isVirtual())
                .as("a blocking read on a virtual thread pins its carrier")
                .isFalse();
        assertThat(reader.get().isDaemon()).isTrue();
    }

    private static void awaitSize(Path file, long size) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while ((!Files.exists(file) || Files.size(file) < size) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }

    private static void awaitContent(Path file, String content) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!(Files.exists(file) && Files.readString(file).equals(content)) && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }
}
