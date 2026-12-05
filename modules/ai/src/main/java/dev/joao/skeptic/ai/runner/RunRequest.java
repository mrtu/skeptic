package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.core.model.PrNumber;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * One {@code claude} call in a prepared run directory.
 *
 * @param budgetUsd the cap for this call: {@code --max-budget-usd}, and the streamed-cost stop
 * @param priorSessionCostUsd what the session had already cost before this call. {@code claude} reports a
 *     resumed session's cost cumulatively (AI-4 probe), so the call's own cost is the reported cost minus this
 */
public record RunRequest(
        RunDirectory directory,
        String prompt,
        Optional<String> resumeSession,
        String model,
        String effort,
        BigDecimal budgetUsd,
        StartupExpectations expectations,
        double priorSessionCostUsd) {

    public RunRequest {
        if (budgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("budget must be positive: " + budgetUsd);
        }
        if (priorSessionCostUsd < 0) {
            throw new IllegalArgumentException("prior cost must not be negative");
        }
    }

    /** A first review: {@code /code-review <N>}. */
    public static RunRequest review(
            RunDirectory directory,
            PrNumber pr,
            String model,
            String effort,
            BigDecimal budgetUsd,
            StartupExpectations expectations) {
        return new RunRequest(
                directory, Invocations.reviewPrompt(pr), Optional.empty(), model, effort, budgetUsd, expectations, 0);
    }

    /** Resume (or repair) a session with the same flags and a new prompt, such as the lint output. */
    public static RunRequest resume(
            RunDirectory directory,
            String sessionId,
            String prompt,
            String model,
            String effort,
            BigDecimal budgetUsd,
            StartupExpectations expectations,
            double priorSessionCostUsd) {
        return new RunRequest(
                directory, prompt, Optional.of(sessionId), model, effort, budgetUsd, expectations, priorSessionCostUsd);
    }

    /** True when the skill expansion is checked: a skill is expected and this is not a resume. */
    public boolean checksExpansion() {
        return expectations.skill().isPresent() && resumeSession.isEmpty();
    }
}
