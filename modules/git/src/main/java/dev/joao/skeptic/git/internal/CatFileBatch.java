package dev.joao.skeptic.git.internal;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/**
 * One long-lived {@code git cat-file --batch} per repository (DESIGN §9.1). Requests are
 * {@code <rev>:<path>\n}, answers are a header line then exactly {@code size} bytes then {@code \n}.
 * Only the raw byte stream is read, never a {@code Reader}, so binary blobs stay intact.
 *
 * <p>{@link #check} makes the {@code --batch-check} variant instead, whose answers are the header line alone, for
 * {@link #size} lookups that never read a body.
 */
final class CatFileBatch implements AutoCloseable {
    private static final Duration GRACE = Duration.ofSeconds(2);
    private static final int MAX_HEADER = 512;

    private final ProcessRunner runner;
    private final Path repo;
    private final boolean contents;
    private @Nullable RunningProcess process;
    private @Nullable InputStream out;

    /** A {@code --batch} reader, for {@link #blob}. */
    CatFileBatch(ProcessRunner runner, Path repo) {
        this(runner, repo, true);
    }

    private CatFileBatch(ProcessRunner runner, Path repo, boolean contents) {
        this.runner = runner;
        this.repo = repo;
        this.contents = contents;
    }

    /** A {@code --batch-check} reader, for {@link #size}. */
    static CatFileBatch check(ProcessRunner runner, Path repo) {
        return new CatFileBatch(runner, repo, false);
    }

    private record Answer(String type, long size, Optional<byte[]> body) {}

    /** The blob's bytes, or empty when the object is missing or is not a blob. */
    synchronized Optional<byte[]> blob(String rev) {
        if (!contents) {
            throw new IllegalStateException("a --batch-check reader has no contents");
        }
        return ask(rev).filter(a -> a.type().equals("blob")).flatMap(Answer::body);
    }

    /** The blob's size in bytes, read from the header only, or empty when it is missing or not a blob. */
    synchronized OptionalLong size(String rev) {
        if (contents) {
            throw new IllegalStateException("size lookups use a --batch-check reader");
        }
        return ask(rev).filter(a -> a.type().equals("blob"))
                .map(a -> OptionalLong.of(a.size()))
                .orElse(OptionalLong.empty());
    }

    private Optional<Answer> ask(String rev) {
        if (rev.indexOf('\n') >= 0 || rev.indexOf('\r') >= 0 || rev.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("object name must be a single line");
        }
        try {
            return request(rev);
        } catch (IOException first) {
            // The process died or the stream broke: restart once and retry
            stop();
            try {
                return request(rev);
            } catch (IOException second) {
                stop();
                throw new InfrastructureException("git cat-file " + mode() + " failed in " + repo, second);
            }
        }
    }

    private String mode() {
        return contents ? "--batch" : "--batch-check";
    }

    private Optional<Answer> request(String rev) throws IOException {
        ensureStarted();
        RunningProcess p = java.util.Objects.requireNonNull(process);
        InputStream in = java.util.Objects.requireNonNull(out);
        OutputStream stdin = p.stdin();
        stdin.write((rev + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();

        String header = readLine(in);
        // "<rev> missing", "<rev> ambiguous", or "<sha> <type> <size>"
        int s1 = header.indexOf(' ');
        int s2 = s1 < 0 ? -1 : header.indexOf(' ', s1 + 1);
        if (s2 < 0 || header.indexOf(' ', s2 + 1) >= 0) {
            return Optional.empty();
        }
        String type = header.substring(s1 + 1, s2);
        String sizeText = header.substring(s2 + 1);
        long size;
        try {
            size = Long.parseLong(sizeText);
        } catch (NumberFormatException e) {
            throw new IOException("bad cat-file header: " + header, e);
        }
        if (size < 0) {
            throw new IOException("bad cat-file size: " + header);
        }
        if (!contents) {
            return Optional.of(new Answer(type, size, Optional.empty()));
        }
        if (size > Integer.MAX_VALUE - 8) {
            throw new IOException("object too large: " + size);
        }
        byte[] body = in.readNBytes((int) size);
        if (body.length != size || in.read() != '\n') {
            throw new IOException("short read from cat-file");
        }
        return Optional.of(new Answer(type, size, Optional.of(body)));
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != '\n') {
            if (b < 0) {
                throw new IOException("cat-file closed its output");
            }
            if (line.size() >= MAX_HEADER) {
                throw new IOException("cat-file header too long");
            }
            line.write(b);
        }
        return line.toString(StandardCharsets.UTF_8);
    }

    private void ensureStarted() {
        if (process != null && process.isAlive()) {
            return;
        }
        stop();
        RunningProcess p = runner.start(ProcessSpec.of("git", "cat-file", mode())
                .in(repo)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .openStdin()
                .build());
        process = p;
        out = new BufferedInputStream(p.stdout());
        // Drain stderr so a chatty git can never block on a full pipe
        Thread drain = Thread.ofVirtual().unstarted(() -> {
            try {
                p.stderr().transferTo(OutputStream.nullOutputStream());
            } catch (IOException ignored) {
                // process ended
            }
        });
        drain.start();
    }

    private void stop() {
        RunningProcess p = process;
        process = null;
        out = null;
        if (p == null) {
            return;
        }
        try {
            p.stdin().close();
        } catch (IOException ignored) {
            // already closed
        }
        try {
            if (p.waitFor(GRACE).isEmpty()) {
                p.terminate(GRACE);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The running process's pid, for tests that check reuse and restart. */
    synchronized Optional<Long> pid() {
        RunningProcess p = process;
        return p != null && p.isAlive() ? Optional.of(p.pid()) : Optional.empty();
    }

    @Override
    public synchronized void close() {
        stop();
    }
}
