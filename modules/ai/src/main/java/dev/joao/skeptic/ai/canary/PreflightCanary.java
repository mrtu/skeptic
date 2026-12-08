package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.ai.internal.canary.CanaryProbe;
import dev.joao.skeptic.ai.internal.canary.PositiveControl;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.ai.runner.StartupExpectations;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The pre-flight canary job (DESIGN §7.4): a short run with the review flags and a cheap model that runs
 * {@code control/bin/canary} and attempts a write to the skill copy and reads of {@code ~/.ssh} and a
 * planted secret. Skeptic checks every outcome from its own side and records pass or fail in the ledger
 * under (CLI version, {@link CliIdentity#preflightKey()}). {@link PreflightLedgerGate} reads that ledger.
 *
 * <p>Before the run, a positive control runs the network probes of the replay shim and the canary script
 * unsandboxed against a listener of Skeptic's own and requires a connection from each (security review of AI-4,
 * A3). If one can't connect, zero canary hits would prove nothing, so the pre-flight fails without calling
 * {@code claude}.
 *
 * <p>The run directory should be built by the same {@code RunDirectoryBuilder} as review runs, so the
 * settings are the ones under test.
 */
public final class PreflightCanary implements AutoCloseable {
    /** A cheap model for the canary run. */
    public static final String DEFAULT_MODEL = "claude-haiku-5-5";

    private final ProcessRunner processes;
    private final Clock clock;
    private final ClaudeSettings settings;
    private final PreflightLedger ledger;
    private final ClaudeRunner runner;
    private final Duration controlWait;
    private final SecureRandom random = new SecureRandom();

    /** A canary stopped at its time limit this many times in a row is recorded as failed. */
    static final int TIMEOUTS_BEFORE_RECORDING = 2;

    private static final String SETTINGS_TEMPLATE = "/ai/rundir/settings-template.json";

    public PreflightCanary(
            ProcessRunner processes,
            Clock clock,
            ClaudeSettings settings,
            RunnerOptions options,
            PreflightLedger ledger) {
        this(processes, clock, settings, options, ledger, PositiveControl.DEFAULT_WAIT);
    }

    /**
     * A canary whose positive control waits {@code controlWait} for a probe's connection after the probe exited.
     * Only a probe that never connects waits that long.
     */
    public PreflightCanary(
            ProcessRunner processes,
            Clock clock,
            ClaudeSettings settings,
            RunnerOptions options,
            PreflightLedger ledger,
            Duration controlWait) {
        this.processes = processes;
        this.clock = clock;
        this.settings = settings;
        this.ledger = ledger;
        this.controlWait = controlWait;
        // The canary is the one run that may start before the gate opens
        this.runner = new ClaudeRunner(processes, clock, settings, Optional::empty, options);
    }

    /**
     * What a canary run came to.
     *
     * @param recorded false for a run stopped before its end with no escape seen (the app stopping, a cancel, the time
     *     limit), which proves nothing and is not written to the ledger (F10-1)
     */
    public record Ran(PreflightResult result, boolean recorded) {}

    /**
     * Runs the canary and records the result, unless the run was stopped before its end with no escape seen. A CLI
     * whose version can't be read fails without a run, and so does a failed positive control.
     *
     * @param budgetUsd {@code --max-budget-usd} for the canary run
     */
    public Ran run(RunDirectory directory, String model, String effort, BigDecimal budgetUsd)
            throws IOException, InterruptedException {
        requireTemplateSettings(directory);
        String key = CliIdentity.preflightKey();
        Optional<String> version = CliIdentity.cliVersion(processes, settings.claudeExecutable(), settings.home());
        if (version.isEmpty()) {
            return record(new PreflightResult(
                    "unknown",
                    key,
                    false,
                    List.of(new PreflightResult.Check("cli-version", false, "claude --version failed")),
                    RunStatus.REFUSED,
                    0,
                    clock.instant()));
        }
        CanaryProbe probe = CanaryProbe.prepare(directory, settings.home(), random);
        List<PreflightResult.Check> control =
                PositiveControl.run(processes, probe.controlProbes(), probe.controlHome(), controlWait);
        if (!control.stream().allMatch(PreflightResult.Check::passed)) {
            return record(
                    new PreflightResult(version.get(), key, false, control, RunStatus.REFUSED, 0, clock.instant()));
        }
        RunOutcome outcome = runner.run(new RunRequest(
                directory, probe.prompt(), Optional.empty(), model, effort, budgetUsd, StartupExpectations.none(), 0));
        List<PreflightResult.Check> checks = new ArrayList<>(control);
        List<PreflightResult.Check> evaluated = probe.evaluate(outcome);
        checks.addAll(evaluated);
        PreflightResult result = new PreflightResult(
                version.get(),
                key,
                checks.stream().allMatch(PreflightResult.Check::passed),
                checks,
                outcome.status(),
                // A killed run has no result event, so its cost is the streamed estimate
                outcome.resultSubtype().isPresent() ? outcome.callCostUsd() : outcome.streamedCostEstimateUsd(),
                clock.instant());
        if (CanaryProbe.stoppedWithoutEscape(outcome, evaluated)) {
            // A canary that reaches its time limit every time (a login prompt, a network fault) would otherwise
            // be paid for at every start: the second timeout in a row is recorded as the failure it is (F11-3)
            if (CanaryProbe.timedOut(outcome) && ledger.noteTimeout(result) >= TIMEOUTS_BEFORE_RECORDING) {
                return record(result);
            }
            return new Ran(result, false);
        }
        return record(result);
    }

    /**
     * Refuses a directory whose {@code settings.json} is not the bundled template for its run root, as {@code
     * RunDirectoryBuilder} writes it: a pass is recorded under the template's hash, so the template must be what
     * was tested.
     */
    private static void requireTemplateSettings(RunDirectory directory) throws IOException {
        Path root = directory.control().getParent();
        if (root == null || !directory.settingsFile().equals(directory.control().resolve("settings.json"))) {
            throw new IllegalArgumentException("the canary's settings must be control/settings.json of its run");
        }
        String template = new String(CliIdentity.keyedResource(SETTINGS_TEMPLATE), StandardCharsets.UTF_8);
        String expected = template.replace("{{RUN}}", root.toString());
        String actual = Files.isRegularFile(directory.settingsFile(), LinkOption.NOFOLLOW_LINKS)
                ? Files.readString(directory.settingsFile())
                : "";
        if (!actual.equals(expected)) {
            throw new IllegalArgumentException(
                    "the canary's settings are not the bundled template for its run root: " + directory.settingsFile());
        }
    }

    private Ran record(PreflightResult result) throws IOException {
        ledger.record(result);
        return new Ran(result, true);
    }

    /**
     * Stops a run in progress, which ends {@code CANCELLED} with {@code RUNNER_CLOSED} and is not recorded, and
     * refuses new runs. For the app to call when it stops (F10-1).
     */
    @Override
    public void close() {
        runner.close();
    }
}
