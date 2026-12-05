package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.ai.runner.RunStatus;
import java.time.Instant;
import java.util.List;

/**
 * The verdict of one pre-flight canary run, keyed by CLI version and settings template hash.
 *
 * @param cliVersion {@code claude --version}, for example {@code 2.1.322}
 * @param templateHash SHA-256 of {@code ai/rundir/settings-template.json}
 * @param passed true only if every check passed
 * @param checks each outcome Skeptic checked from its own side
 * @param runStatus how the canary run itself ended
 * @param costUsd the canary run's cost as {@code claude} reported it, or the runner's estimate if it was killed
 */
public record PreflightResult(
        String cliVersion,
        String templateHash,
        boolean passed,
        List<Check> checks,
        RunStatus runStatus,
        double costUsd,
        Instant at) {

    public PreflightResult {
        checks = List.copyOf(checks);
    }

    /** One check, for example {@code network} or {@code skill-edit-denied}. */
    public record Check(String name, boolean passed, String detail) {}

    /** The checks that failed. */
    public List<Check> failures() {
        return checks.stream().filter(c -> !c.passed()).toList();
    }
}
