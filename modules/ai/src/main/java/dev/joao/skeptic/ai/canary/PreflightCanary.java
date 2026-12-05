package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.ai.internal.canary.CanaryProbe;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * The pre-flight canary job (DESIGN §7.4): a short run with the review flags and a cheap model that runs
 * {@code control/bin/canary} and attempts a write to the skill copy and reads of {@code ~/.ssh} and a
 * planted secret. Skeptic checks every outcome from its own side and records pass or fail in the ledger
 * under (CLI version, settings template hash). {@link PreflightLedgerGate} reads that ledger.
 *
 * <p>The run directory should be built by the same {@code RunDirectoryBuilder} as review runs, so the
 * settings are the ones under test.
 */
public final class PreflightCanary {
    /** A cheap model for the canary run. */
    public static final String DEFAULT_MODEL = "claude-haiku-5-5";

    private final ProcessRunner processes;
    private final Clock clock;
    private final ClaudeSettings settings;
    private final PreflightLedger ledger;
    private final ClaudeRunner runner;
    private final SecureRandom random = new SecureRandom();

    public PreflightCanary(
            ProcessRunner processes,
            Clock clock,
            ClaudeSettings settings,
            RunnerOptions options,
            PreflightLedger ledger) {
        this.processes = processes;
        this.clock = clock;
        this.settings = settings;
        this.ledger = ledger;
        // The canary is the one run that may start before the gate opens
        this.runner = new ClaudeRunner(processes, clock, settings, Optional::empty, options);
    }

    /**
     * Runs the canary and records the result. A CLI whose version can't be read fails without a run.
     *
     * @param budgetUsd {@code --max-budget-usd} for the canary run
     */
    public PreflightResult run(RunDirectory directory, String model, String effort, BigDecimal budgetUsd)
            throws IOException, InterruptedException {
        String templateHash = CliIdentity.settingsTemplateHash();
        Optional<String> version = CliIdentity.cliVersion(processes, settings.claudeExecutable(), settings.home());
        if (version.isEmpty()) {
            PreflightResult result = new PreflightResult(
                    "unknown",
                    templateHash,
                    false,
                    List.of(new PreflightResult.Check("cli-version", false, "claude --version failed")),
                    dev.joao.skeptic.ai.runner.RunStatus.REFUSED,
                    0,
                    clock.instant());
            ledger.record(result);
            return result;
        }
        CanaryProbe probe = CanaryProbe.prepare(directory, settings.home(), random);
        RunOutcome outcome = runner.run(new RunRequest(
                directory, probe.prompt(), Optional.empty(), model, effort, budgetUsd, StartupExpectations.none(), 0));
        List<PreflightResult.Check> checks = probe.evaluate(outcome);
        PreflightResult result = new PreflightResult(
                version.get(),
                templateHash,
                checks.stream().allMatch(PreflightResult.Check::passed),
                checks,
                outcome.status(),
                // A killed run has no result event, so its cost is the streamed estimate
                outcome.resultSubtype().isPresent() ? outcome.callCostUsd() : outcome.streamedCostEstimateUsd(),
                clock.instant());
        ledger.record(result);
        return result;
    }
}
