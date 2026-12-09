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
import java.util.concurrent.ThreadFactory;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

    /** Platform daemon threads for the stderr drains, which block for each child's whole life. */
    static final ThreadFactory DRAIN_THREADS =
            Thread.ofPlatform().name("cat-file-stderr-", 0).daemon().factory();

    private static final int MAX_HEADER = 512;
    /** An object's header: its full sha (SHA-1 or SHA-256), type and size. */
    private static final Pattern FOUND = Pattern.compile("[0-9a-f]{40}(?:[0-9a-f]{24})? ([a-z]+) ([0-9]{1,18})");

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
        // "<sha> <type> <size>" for an object. Every other answer ("<rev> missing", "<rev> ambiguous") carries
        // no body and names the request, whose path may hold spaces, so it is matched by pattern, never by
        // counting spaces (wave 3 review, F1-2)
        Matcher found = FOUND.matcher(header);
        if (!found.matches()) {
            return Optional.empty();
        }
        String type = found.group(1);
        long size = Long.parseLong(found.group(2));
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

    /**
     * One answer line. Only its first {@link #MAX_HEADER} bytes are kept: an object header is far shorter, and a
     * longer line is a {@code missing} answer echoing a long request, which is read to its end so the next answer
     * starts in the right place.
     */
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != '\n') {
            if (b < 0) {
                throw new IOException("cat-file closed its output");
            }
            if (line.size() < MAX_HEADER) {
                line.write(b);
            }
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
        // Drain stderr so a chatty git can never block on a full pipe. On a platform thread: the drain blocks for the
        // child's whole life, and a virtual thread blocked in a pipe read pins its carrier (wave M3 review, X-2)
        Thread drain = DRAIN_THREADS.newThread(() -> {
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
