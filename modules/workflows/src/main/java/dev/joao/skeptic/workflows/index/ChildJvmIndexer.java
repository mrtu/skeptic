package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.workflows.internal.index.ReportJson;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Runs one index in a child JVM ({@link IndexSettings.ChildJvm}) and reads the report it writes. The child's stdout
 * goes to {@code index.log} in the job's directory, its stderr's last {@value #STDERR_TAIL} bytes into the failure
 * reason. The timeout is measured on a monotonic source, which stops while the Mac sleeps: it counts run time only
 * (JOB-2).
 */
final class ChildJvmIndexer {
    static final Duration POLL = Duration.ofMillis(100);
    /** SIGTERM, then SIGKILL after this (DESIGN §5.5). */
    static final Duration GRACE = Duration.ofSeconds(10);
    /** The JVM's exit status for {@code -XX:+ExitOnOutOfMemoryError}. */
    static final int OUT_OF_MEMORY = 3;

    static final int STDERR_TAIL = 4096;

    /** How a child run ended. */
    sealed interface Result {}

    /** The child wrote its report: the run is ready or failed, as it says. */
    record Reported(IndexReport report) implements Result {}

    /** The child ended without a report. Its run may be left indexing. */
    record Died(String reason) implements Result {}

    /** The job was cancelled and the child terminated. Its run may be left indexing. */
    record Cancelled() implements Result {}

    /** The child's stdout, in the job's directory. */
    static final String LOG = "index.log";

    private final ProcessRunner runner;
    private final IndexSettings.ChildJvm child;
    private final LongSupplier nanos;

    /** @param nanos the monotonic source of the timeout, in nanoseconds */
    ChildJvmIndexer(ProcessRunner runner, IndexSettings.ChildJvm child, LongSupplier nanos) {
        this.runner = runner;
        this.child = child;
        this.nanos = nanos;
    }

    /** The command that indexes {@code source} as {@code commit}, writing {@code report}. */
    List<String> command(CommitSha commit, Path source, Path report, IndexerConfig config) {
        List<String> command = new ArrayList<>();
        command.add(child.java().toString());
        command.add("-Xmx" + child.maxHeap());
        command.add("-XX:+ExitOnOutOfMemoryError");
        command.addAll(child.jvmOptions());
        command.add("-cp");
        command.add(child.classpath());
        command.add(child.mainClass());
        command.addAll(IndexLauncher.arguments(commit, source, child.indexDb(), report, config));
        return command;
    }

    Result run(CommitSha commit, Path source, Path jobDir, IndexerConfig config, BooleanSupplier cancelled)
            throws InterruptedException {
        Path report = jobDir.resolve("report.json");
        ProcessSpec spec = ProcessSpec.of(command(commit, source, report, config))
                .in(jobDir)
                .openStdin()
                .stdoutToFile(jobDir.resolve(LOG))
                .maxFileBytes(IndexSettings.LOG_BYTES)
                .timeout(child.timeout())
                .build();
        RunningProcess process = runner.start(spec);
        StderrTail stderr = new StderrTail(process.stderr());
        // A platform thread: a blocking read on a virtual one can pin its carrier (X-2, wave M3b review N20-7)
        Thread drain = Thread.ofPlatform()
                .name("index-stderr-" + process.pid())
                .daemon()
                .start(stderr);
        long deadline = nanos.getAsLong() + child.timeout().toNanos();
        try {
            Optional<Integer> exit = Optional.empty();
            while (exit.isEmpty()) {
                exit = process.waitFor(POLL);
                if (exit.isPresent()) {
                    break;
                }
                if (cancelled.getAsBoolean()) {
                    process.terminate(GRACE);
                    return new Cancelled();
                }
                if (nanos.getAsLong() - deadline > 0) {
                    process.terminate(GRACE);
                    return new Died("The index ran longer than " + child.timeout() + " and was stopped.");
                }
            }
            drain.join(GRACE);
            int status = exit.get();
            if (status == IndexLauncher.OK && Files.isRegularFile(report)) {
                try {
                    return new Reported(ReportJson.read(Files.readString(report, StandardCharsets.UTF_8)));
                } catch (IOException | IllegalArgumentException e) {
                    return new Died("The index process wrote an unreadable report: " + e.getMessage());
                }
            }
            return new Died(died(status, stderr.text()));
        } finally {
            stop(process);
        }
    }

    private String died(int status, String stderr) {
        String why = status == OUT_OF_MEMORY
                ? "ran out of memory (-Xmx" + child.maxHeap() + ")"
                : "exited with status " + status + " without a report";
        return "The index process " + why + (stderr.isBlank() ? "." : ": " + stderr.strip());
    }

    /** Closes the child's stdin and makes sure it is gone, also when the handler was interrupted. */
    private static void stop(RunningProcess process) {
        try {
            process.stdin().close();
        } catch (IOException e) {
            // Already closed with the process
        }
        if (process.isAlive()) {
            boolean interrupted = Thread.interrupted();
            try {
                process.terminate(GRACE);
            } catch (InterruptedException e) {
                interrupted = true;
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /** Reads a stream to its end, keeping the last {@value #STDERR_TAIL} bytes. */
    static final class StderrTail implements Runnable {
        private final InputStream in;
        private final byte[] tail = new byte[STDERR_TAIL];
        private int length;

        StderrTail(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[8192];
            try (in) {
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    append(buffer, n);
                }
            } catch (IOException e) {
                // The process is gone: keep what was read
            }
        }

        private synchronized void append(byte[] buffer, int n) {
            int keep = Math.min(n, STDERR_TAIL);
            int from = n - keep;
            int overflow = Math.max(0, length + keep - STDERR_TAIL);
            if (overflow > 0) {
                System.arraycopy(tail, overflow, tail, 0, length - overflow);
                length -= overflow;
            }
            System.arraycopy(buffer, from, tail, length, keep);
            length += keep;
        }

        synchronized String text() {
            return new String(tail, 0, length, StandardCharsets.UTF_8);
        }
    }
}
