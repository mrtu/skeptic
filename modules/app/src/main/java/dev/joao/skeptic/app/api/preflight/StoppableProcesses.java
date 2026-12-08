package dev.joao.skeptic.app.api.preflight;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * A {@link ProcessRunner} that remembers the long-running processes it started and terminates those still alive on
 * {@link #close()}, then refuses to start more (short commands still run, F10-2). The pre-flight canary builds its own {@code ClaudeRunner}, which no
 * {@code ProcessOwner} can reach, so its {@code claude} is stopped through the runner it was given (F6-2).
 */
@Slf4j
final class StoppableProcesses implements ProcessRunner, AutoCloseable {
    private final ProcessRunner delegate;
    private final Duration grace;
    private final List<RunningProcess> started = new ArrayList<>();
    private boolean closed;

    /** @param grace SIGTERM to SIGKILL on close */
    StoppableProcesses(ProcessRunner delegate, Duration grace) {
        this.delegate = delegate;
        this.grace = grace;
    }

    /**
     * Runs a short command, also after {@link #close()}: it ends by its own timeout, and a run that is being stopped
     * needs {@code ps}, {@code lsof} and {@code kill} for its leftover sweep (F10-2). Only {@link #start} is refused.
     */
    @Override
    public ProcessResult run(ProcessSpec spec) {
        return delegate.run(spec);
    }

    @Override
    public RunningProcess start(ProcessSpec spec) {
        synchronized (started) {
            refuseIfClosed(spec);
            started.removeIf(process -> !process.isAlive());
            RunningProcess process = delegate.start(spec);
            started.add(process);
            return process;
        }
    }

    /** The started processes still alive, for tests. */
    int alive() {
        synchronized (started) {
            return (int) started.stream().filter(RunningProcess::isAlive).count();
        }
    }

    /** Terminates every started process still alive (SIGTERM, then SIGKILL after the grace) and refuses new ones. */
    @Override
    public void close() {
        List<RunningProcess> alive;
        synchronized (started) {
            closed = true;
            alive = started.stream().filter(RunningProcess::isAlive).toList();
            started.clear();
        }
        boolean interrupted = false;
        for (RunningProcess process : alive) {
            try {
                process.terminate(grace);
            } catch (InterruptedException e) {
                interrupted = true;
            } catch (RuntimeException e) {
                log.warn("Could not stop process {}", process.pid(), e);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void refuseIfClosed(ProcessSpec spec) {
        if (closed) {
            throw new InfrastructureException(
                    "Skeptic is stopping, not starting " + spec.command().getFirst());
        }
    }
}
