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
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * ProcessRunner implementation using JDK ProcessBuilder. Runs processes with argument arrays only (no
 * shell), bounded timeouts, and kills process trees on termination.
 *
 * <p>The tree is not a POSIX process group: it is the root and the descendants {@link ProcessHandle#descendants()}
 * lists when termination starts, by parent pid. Each gets SIGTERM. After the grace, every one of them still alive
 * gets SIGKILL, whether or not the root has exited, so a child that ignores SIGTERM dies even when its parent
 * obeyed it (wave 3 review, F1-4). Descendants started during the grace by a root still alive are killed too. A
 * process that left the tree before termination started (a double fork whose middle process has exited) is not
 * found.
 */
public final class JdkProcessRunner implements ProcessRunner {

    /** How long the runner waits for the tree to exit after SIGTERM before SIGKILL. */
    private static final Duration GRACE = Duration.ofSeconds(5);

    /**
     * Runs to completion. Stdin is written and both streams are read concurrently, each into a buffer capped at
     * {@link ProcessSpec#maxOutputBytes()}. A stream that would exceed the cap stops being read and the process
     * tree is terminated, and the result is marked truncated. Stdout written to a file is read the same way into the
     * file, capped at {@link ProcessSpec#maxFileBytes()}. On timeout the tree is terminated too.
     */
    @Override
    public ProcessResult run(ProcessSpec spec) {
        // Elapsed time is a duration, not a wall-clock reading, so it uses the monotonic clock
        long start = System.nanoTime();
        ProcessBuilder pb = buildProcess(spec);
        Optional<OutputStream> file = Optional.empty();
        if (spec.stdoutFile().isPresent()) {
            try {
                file = Optional.of(Files.newOutputStream(spec.stdoutFile().get()));
            } catch (IOException e) {
                throw new InfrastructureException(
                        "cannot write " + spec.stdoutFile().get(), e);
            }
        }
        Process process;
        try {
            process = startProcess(pb, spec.executable());
        } catch (IOException | RuntimeException e) {
            file.ifPresent(JdkProcessRunner::closeQuietly);
            throw e instanceof InfrastructureException infra
                    ? infra
                    : new InfrastructureException("cannot run " + spec.executable(), e);
        }

        CompletableFuture<Void> overflow = new CompletableFuture<>();
        CappedReader stdout = file.isPresent()
                ? CappedReader.start(process.getInputStream(), file.get(), spec.maxFileBytes(), overflow)
                : CappedReader.start(process.getInputStream(), spec.maxOutputBytes(), overflow);
        CappedReader stderr = CappedReader.start(process.getErrorStream(), spec.maxOutputBytes(), overflow);
        writeStdin(process, spec.stdin());

        try {
            boolean timedOut = false;
            try {
                CompletableFuture.anyOf(process.onExit(), overflow)
                        .get(spec.timeout().toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                timedOut = true;
            } catch (ExecutionException e) {
                throw new InfrastructureException("error waiting for " + spec.executable(), e);
            }
            boolean killed = process.isAlive();
            if (killed) {
                terminateTree(process.toHandle(), GRACE);
            }
            // After a kill, a reader can be stuck behind a grandchild that escaped the tree, so wait only so long
            Optional<Duration> readerWait = killed ? Optional.of(GRACE) : Optional.empty();
            byte[] out = stdout.finish(readerWait);
            byte[] err = stderr.finish(readerWait);
            boolean truncated = overflow.isDone();
            if (!killed && !truncated) {
                stdout.rethrow();
                stderr.rethrow();
            }
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            return new ProcessResult(process.exitValue(), out, err, elapsed, timedOut, truncated);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            throw new InfrastructureException("interrupted while running " + spec.executable(), e);
        }
    }

    /** Writes stdin on its own thread, so a process that writes before it reads cannot deadlock with us. */
    private static void writeStdin(Process process, Optional<byte[]> bytes) {
        OutputStream in = process.getOutputStream();
        if (bytes.isEmpty()) {
            closeQuietly(in);
            return;
        }
        byte[] data = bytes.get();
        Thread.ofVirtual().name("stdin-" + process.pid()).start(() -> {
            try (in) {
                in.write(data);
            } catch (IOException e) {
                // The process exited or closed stdin without reading all of it, which is its choice
            }
        });
    }

    private static void closeQuietly(OutputStream out) {
        try {
            out.close();
        } catch (IOException e) {
            // already closed by the process exiting
        }
    }

    /**
     * Reads one stream on a virtual thread into a buffer, or a file, of at most {@code max} bytes. When more arrives
     * it keeps the first {@code max}, stops reading and completes {@code overflow}.
     */
    static final class CappedReader {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final OutputStream sink;
        private final boolean toFile;
        private final long max;
        private final CompletableFuture<Void> overflow;
        private final Thread thread;
        private long written;
        private volatile @Nullable IOException failure;

        private CappedReader(InputStream in, Optional<OutputStream> file, long max, CompletableFuture<Void> overflow) {
            this.sink = file.isPresent() ? file.get() : buffer;
            this.toFile = file.isPresent();
            this.max = max;
            this.overflow = overflow;
            this.thread = Thread.ofVirtual().unstarted(() -> read(in));
        }

        static CappedReader start(InputStream in, long max, CompletableFuture<Void> overflow) {
            CappedReader reader = new CappedReader(in, Optional.empty(), max, overflow);
            reader.thread.start();
            return reader;
        }

        /** Writes the stream to {@code file}, which the reader closes when the stream ends or the cap is reached. */
        static CappedReader start(InputStream in, OutputStream file, long max, CompletableFuture<Void> overflow) {
            CappedReader reader = new CappedReader(in, Optional.of(file), max, overflow);
            reader.thread.start();
            return reader;
        }

        private void read(InputStream in) {
            byte[] chunk = new byte[8192];
            try (in) {
                int n;
                while ((n = in.read(chunk)) != -1) {
                    synchronized (buffer) {
                        long room = max - written;
                        if (n > room) {
                            sink.write(chunk, 0, (int) room);
                            written = max;
                            overflow.complete(null);
                            return;
                        }
                        sink.write(chunk, 0, n);
                        written += n;
                    }
                }
            } catch (IOException e) {
                failure = e;
            } finally {
                if (toFile) {
                    closeFile();
                }
            }
        }

        private void closeFile() {
            try {
                sink.close();
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                }
            }
        }

        /**
         * Waits for the stream to end, at most {@code wait} if given, then returns what was read: nothing for a
         * stream written to a file.
         */
        byte[] finish(Optional<Duration> wait) throws InterruptedException {
            if (wait.isPresent()) {
                thread.join(wait.get());
            } else {
                thread.join();
            }
            synchronized (buffer) {
                return buffer.toByteArray();
            }
        }

        void rethrow() {
            IOException e = failure;
            if (e != null) {
                throw new InfrastructureException("error reading process output", e);
            }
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

    /**
     * SIGTERM to the root and every descendant, then SIGKILL to each of them still alive once the grace has passed,
     * then waits for the root.
     */
    static void terminateTree(ProcessHandle root, Duration grace) throws InterruptedException {
        List<ProcessHandle> tree = new ArrayList<>(root.descendants().toList());
        tree.add(root);
        for (ProcessHandle handle : tree) {
            handle.destroy();
        }

        // Wait for each of them in turn, all against one deadline
        long deadline = System.nanoTime() + grace.toNanos();
        for (ProcessHandle handle : tree) {
            long left = deadline - System.nanoTime();
            if (left <= 0) {
                break;
            }
            try {
                handle.onExit().get(left, TimeUnit.NANOSECONDS);
            } catch (TimeoutException | ExecutionException e) {
                // still alive at the deadline: killed below
            }
        }

        // Every survivor, whether or not the root obeyed, and what a living root started meanwhile
        List<ProcessHandle> survivors = new ArrayList<>(tree);
        if (root.isAlive()) {
            survivors.addAll(root.descendants().toList());
        }
        for (ProcessHandle handle : survivors) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
        try {
            root.onExit().get();
        } catch (ExecutionException e) {
            // onExit never completes exceptionally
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
            terminateTree(process.toHandle(), grace);
            process.waitFor();
        }
    }
}
