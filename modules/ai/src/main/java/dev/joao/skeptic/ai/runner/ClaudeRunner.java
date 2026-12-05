package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.internal.runner.RunExecution;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.time.Clock;
import java.util.Optional;

/**
 * Runs {@code claude -p} for a prepared run directory (DESIGN §7.3-7.6).
 *
 * <p>Before launch it installs the {@code gh} and {@code linear} replay shims into {@code control/bin} and
 * opens the per-run canary port. While running it writes {@code <run>/trace.jsonl}, checks the start-up
 * assertions on {@code system/init} and the skill expansion in the session transcript, stops the run if
 * the streamed cost passes the cap, and kills it if the canary is reached during or after a Bash call. It
 * refuses to start while the {@link PreflightGate} refuses.
 */
public final class ClaudeRunner {
    private final ProcessRunner processes;
    private final Clock clock;
    private final ClaudeSettings settings;
    private final PreflightGate gate;
    private final RunnerOptions options;

    public ClaudeRunner(
            ProcessRunner processes, Clock clock, ClaudeSettings settings, PreflightGate gate, RunnerOptions options) {
        this.processes = processes;
        this.clock = clock;
        this.settings = settings;
        this.gate = gate;
        this.options = options;
    }

    /** Starts a run. A refused or unlaunchable run returns a handle whose outcome is already known. */
    public RunHandle start(RunRequest request, RunListener listener) {
        Optional<String> refusal = gate.refusal();
        if (refusal.isPresent()) {
            return RunExecution.refused(processes, clock, settings, options, request, refusal.get());
        }
        return new RunExecution(processes, clock, settings, options, request, listener).launch();
    }

    /** Starts a run and waits for its outcome. */
    public RunOutcome run(RunRequest request) throws InterruptedException {
        return start(request, RunListener.none()).await();
    }

    public ClaudeSettings settings() {
        return settings;
    }
}
