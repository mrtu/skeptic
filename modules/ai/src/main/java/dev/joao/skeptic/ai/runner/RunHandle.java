package dev.joao.skeptic.ai.runner;

import java.time.Duration;
import java.util.Optional;

/** A run in progress. */
public interface RunHandle {
    /**
     * Cancels the run: SIGTERM to the whole process tree, SIGKILL after the grace period (DESIGN §5.5).
     * Returns once the process has exited. Does nothing if the run already ended.
     */
    void cancel() throws InterruptedException;

    /** Waits for the outcome. */
    RunOutcome await() throws InterruptedException;

    /** Waits at most {@code timeout}. Empty if the run is still going. */
    Optional<RunOutcome> await(Duration timeout) throws InterruptedException;

    /** The process id, empty if it never started. */
    Optional<Long> pid();
}
