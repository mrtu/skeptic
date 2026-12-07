package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.internal.runner.RunExecution;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Runs {@code claude -p} for a prepared run directory (DESIGN §7.3-7.6).
 *
 * <p>Before launch it installs the {@code gh} and {@code linear} replay shims into {@code control/bin} and
 * opens the per-run canary port. {@code claude} runs as the leader of its own process group. While running it
 * writes {@code <run>/trace.jsonl}, checks the start-up assertions on {@code system/init} and the skill expansion
 * in the session transcript, stops the run if the streamed cost passes the cap, and kills it on any connection to
 * the canary port, whenever it arrives. When the run ends, for any reason, the whole process group is killed. It
 * refuses to start while the {@link PreflightGate} refuses, and after {@link #close()}.
 */
public final class ClaudeRunner implements AutoCloseable {
    private final ProcessRunner processes;
    private final Clock clock;
    private final LongSupplier nanos;
    private final ClaudeSettings settings;
    private final PreflightGate gate;
    private final RunnerOptions options;
    private final Set<RunExecution> live = ConcurrentHashMap.newKeySet();
    private final Object lock = new Object();
    private boolean closed;

    /** A runner whose deadlines are measured on {@link System#nanoTime()}, which stops while the Mac sleeps. */
    public ClaudeRunner(
            ProcessRunner processes, Clock clock, ClaudeSettings settings, PreflightGate gate, RunnerOptions options) {
        this(processes, clock, System::nanoTime, settings, gate, options);
    }

    /**
     * A runner with its own monotonic source.
     *
     * @param nanos the source of the expansion timeout and the maximum duration, in nanoseconds (wave 3 review
     *     F4-3). Only differences between its values matter. {@code clock} dates canary hits
     */
    public ClaudeRunner(
            ProcessRunner processes,
            Clock clock,
            LongSupplier nanos,
            ClaudeSettings settings,
            PreflightGate gate,
            RunnerOptions options) {
        this.processes = processes;
        this.clock = clock;
        this.nanos = nanos;
        this.settings = settings;
        this.gate = gate;
        this.options = options;
    }

    /** Starts a run. A refused or unlaunchable run returns a handle whose outcome is already known. */
    public RunHandle start(RunRequest request, RunListener listener) {
        Optional<String> refusal = gate.refusal();
        if (refusal.isPresent()) {
            return RunExecution.refused(
                    processes, clock, nanos, settings, options, request, "PREFLIGHT_NOT_PASSED", refusal.get());
        }
        RunExecution execution = new RunExecution(processes, clock, nanos, settings, options, request, listener);
        synchronized (lock) {
            if (closed) {
                return RunExecution.refused(
                        processes, clock, nanos, settings, options, request, "RUNNER_CLOSED", "the runner is closed");
            }
            live.add(execution);
        }
        execution.whenDone(() -> live.remove(execution));
        return execution.launch();
    }

    /** Starts a run and waits for its outcome. */
    public RunOutcome run(RunRequest request) throws InterruptedException {
        return start(request, RunListener.none()).await();
    }

    /**
     * Stops every live run and refuses new ones (cross-cutting review X1): each run ends {@code CANCELLED} with
     * {@code RUNNER_CLOSED}, its process group is sent SIGTERM, then SIGKILL after the grace period, and this returns
     * once every outcome is known. For the app to call on shutdown. Calling it again does nothing more.
     */
    @Override
    public void close() {
        List<RunExecution> running;
        synchronized (lock) {
            closed = true;
            running = List.copyOf(live);
        }
        for (RunExecution execution : running) {
            execution.shutDown();
        }
        boolean interrupted = false;
        for (RunExecution execution : running) {
            while (true) {
                try {
                    execution.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** The runs started and not yet ended. */
    int liveRuns() {
        return live.size();
    }

    public ClaudeSettings settings() {
        return settings;
    }
}
