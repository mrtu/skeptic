package dev.joao.skeptic.cli.internal;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.*;
import org.jspecify.annotations.Nullable;

/**
 * ProcessRunner implementation using JDK ProcessBuilder. Runs processes with argument arrays only (no
 * shell), bounded timeouts, and kills whole process trees on termination.
 */
public final class JdkProcessRunner implements ProcessRunner {

    @Override
    public ProcessResult run(ProcessSpec spec) {
        // Elapsed time is a duration, not a wall-clock reading, so it uses the monotonic clock
        long start = System.nanoTime();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            ProcessBuilder pb = buildProcess(spec);

            // Handle stdout redirection
            if (spec.stdoutFile().isPresent()) {
                pb.redirectOutput(spec.stdoutFile().get().toFile());
            }

            Process process = startProcess(pb, spec.executable());

            // Write stdin if provided
            if (spec.stdin().isPresent()) {
                try (OutputStream out = process.getOutputStream()) {
                    out.write(spec.stdin().get());
                }
            } else {
                process.getOutputStream().close();
            }

            // Start concurrent readers for stdout and stderr
            Future<byte[]> stdoutFuture = null;
            if (!spec.stdoutFile().isPresent()) {
                stdoutFuture = executor.submit(() -> readAllBytes(process.getInputStream()));
            }
            Future<byte[]> stderrFuture = executor.submit(() -> readAllBytes(process.getErrorStream()));

            // Wait with timeout
            boolean completed = process.waitFor(spec.timeout().toMillis(), TimeUnit.MILLISECONDS);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

            if (!completed) {
                // Timeout - terminate the whole process tree
                terminateTree(process, Duration.ofSeconds(5));

                // Try to get whatever output we captured so far
                byte[] stdout = captureOrEmpty(stdoutFuture);
                byte[] stderr = captureOrEmpty(stderrFuture);

                return new ProcessResult(process.exitValue(), stdout, stderr, elapsed, true);
            }

            // Process completed normally - wait for readers to finish
            byte[] stdout;
            if (spec.stdoutFile().isPresent()) {
                stdout = new byte[0];
            } else {
                if (stdoutFuture == null) {
                    throw new InfrastructureException("stdout future is null but file not present");
                }
                stdout = stdoutFuture.get();
            }
            byte[] stderr = stderrFuture.get();

            return new ProcessResult(process.exitValue(), stdout, stderr, elapsed, false);
        } catch (IOException e) {
            throw new InfrastructureException("cannot run " + spec.executable(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InfrastructureException("interrupted while running " + spec.executable(), e);
        } catch (ExecutionException e) {
            throw new InfrastructureException("error reading process output for " + spec.executable(), e);
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Tries to get the result from a future with a short timeout, returns empty array if unavailable.
     */
    private byte[] captureOrEmpty(@Nullable Future<byte[]> future) {
        if (future == null) {
            return new byte[0];
        }
        try {
            return future.get(100, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException | ExecutionException e) {
            return new byte[0];
        }
    }

    @Override
    public RunningProcess start(ProcessSpec spec) {
        try {
            ProcessBuilder pb = buildProcess(spec);
            Process process = startProcess(pb, spec.executable());

            // Handle stdin if provided in spec
            if (spec.stdin().isPresent()) {
                try (OutputStream out = process.getOutputStream()) {
                    out.write(spec.stdin().get());
                }
            } else if (!spec.openStdin()) {
                // Close stdin by default
                process.getOutputStream().close();
            }

            return new JdkRunningProcess(process);
        } catch (IOException e) {
            throw new InfrastructureException("cannot start " + spec.executable(), e);
        }
    }

    private ProcessBuilder buildProcess(ProcessSpec spec) {
        ProcessBuilder pb = new ProcessBuilder(spec.command());
        pb.directory(spec.workingDirectory().toFile());

        // Set environment
        Map<String, String> env = pb.environment();
        if (!spec.inheritEnvironment()) {
            env.clear();
        }
        env.putAll(spec.environment());

        return pb;
    }

    private Process startProcess(ProcessBuilder pb, String executable) throws IOException {
        try {
            return pb.start();
        } catch (IOException e) {
            throw new InfrastructureException("cannot run " + executable + ": command not found or not executable", e);
        }
    }

    private byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    private void terminateTree(Process process, Duration grace) throws InterruptedException {
        // Get all descendant processes
        List<ProcessHandle> descendants =
                new ArrayList<>(process.toHandle().descendants().toList());
        descendants.add(process.toHandle());

        // Send SIGTERM to all
        for (ProcessHandle handle : descendants) {
            handle.destroy();
        }

        // Wait for grace period
        boolean exited = process.waitFor(grace.toMillis(), TimeUnit.MILLISECONDS);

        // Force kill if still alive
        if (!exited) {
            for (ProcessHandle handle : descendants) {
                if (handle.isAlive()) {
                    handle.destroyForcibly();
                }
            }
            process.waitFor();
        }
    }

    private static final class JdkRunningProcess implements RunningProcess {
        private final Process process;

        JdkRunningProcess(Process process) {
            this.process = process;
        }

        @Override
        public long pid() {
            return process.pid();
        }

        @Override
        public OutputStream stdin() {
            return process.getOutputStream();
        }

        @Override
        public InputStream stdout() {
            return process.getInputStream();
        }

        @Override
        public InputStream stderr() {
            return process.getErrorStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            return process.waitFor();
        }

        @Override
        public Optional<Integer> waitFor(Duration timeout) throws InterruptedException {
            boolean completed = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return completed ? Optional.of(process.exitValue()) : Optional.empty();
        }

        @Override
        public boolean isAlive() {
            return process.isAlive();
        }

        @Override
        public void terminate(Duration grace) throws InterruptedException {
            // Get all descendant processes
            List<ProcessHandle> descendants =
                    new ArrayList<>(process.toHandle().descendants().toList());
            descendants.add(process.toHandle());

            // Send SIGTERM to all
            for (ProcessHandle handle : descendants) {
                handle.destroy();
            }

            // Wait for grace period
            boolean exited = process.waitFor(grace.toMillis(), TimeUnit.MILLISECONDS);

            // Force kill if still alive
            if (!exited) {
                for (ProcessHandle handle : descendants) {
                    if (handle.isAlive()) {
                        handle.destroyForcibly();
                    }
                }
                process.waitFor();
            }
        }
    }
}
