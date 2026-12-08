package dev.joao.skeptic.core.process;

import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Optional;

/** A process started with {@link ProcessRunner#start}. The caller must read both streams or redirect them. */
public interface RunningProcess {
    long pid();

    /**
     * Standard input stream. Write to this stream to send data to the process, then close it.
     * If the {@link ProcessSpec} had {@code stdin} bytes, those are written and the stream is
     * closed before {@code start()} returns.
     */
    OutputStream stdin();

    InputStream stdout();

    InputStream stderr();

    /** Blocks until the process exits and returns its exit status. */
    int waitFor() throws InterruptedException;

    /** Waits at most {@code timeout}. Empty if it is still running. */
    Optional<Integer> waitFor(Duration timeout) throws InterruptedException;

    boolean isAlive();

    /**
     * Sends SIGTERM to the process and every descendant, then SIGKILL to each still alive after {@code grace}
     * (DESIGN §5.5). Returns once the process has exited.
     */
    void terminate(Duration grace) throws InterruptedException;
}
