package dev.joao.skeptic.ai.runner;

import dev.joao.skeptic.ai.rundir.AskDirectory;
import dev.joao.skeptic.ai.rundir.ContextWorkspace;
import dev.joao.skeptic.ai.rundir.ExplainDirectory;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.rundir.RunWorkspace;
import dev.joao.skeptic.core.model.PrNumber;
import java.math.BigDecimal;
import java.util.Optional;

/**
 * One {@code claude} call in a prepared run directory: a review's ({@link RunDirectory}), or a read-only context
 * run's ({@link ContextWorkspace}: an ask's {@link AskDirectory} or an explanation's {@link ExplainDirectory}).
 *
 * @param directory where the call runs. Its kind decides the invocation and the start-up assertions
 * @param budgetUsd the cap for this call: {@code --max-budget-usd}, and the streamed-cost stop
 * @param priorSessionCostUsd what the session had already cost before this call. {@code claude} reports a
 *     resumed session's cost cumulatively (AI-4 probe), so the call's own cost is the reported cost minus this
 */
public record RunRequest(
        RunWorkspace directory,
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
        if (directory instanceof ContextWorkspace context) {
            // A context run (an ask, THR §2.2, or an explanation, AI-9) is always a fresh session with its kind's
            // fixed prompt, no skill, and exactly its MCP tool set: a request that says otherwise is a wiring
            // mistake, refused before anything starts
            String kind = context instanceof AskDirectory ? "an ask" : "an explanation";
            if (!prompt.equals(Invocations.prompt(context))) {
                throw new IllegalArgumentException(kind + " runs with the fixed prompt only");
            }
            if (resumeSession.isPresent() || priorSessionCostUsd != 0) {
                throw new IllegalArgumentException(kind + " never resumes a session");
            }
            if (expectations.skill().isPresent() || expectations.skillVersion().isPresent()) {
                throw new IllegalArgumentException(kind + " loads no skill");
            }
            if (expectations.mcp().isEmpty() || !expectations.mcp().get().exact()) {
                throw new IllegalArgumentException(kind + " expects exactly its MCP tool set");
            }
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

    /**
     * An agent's turn on one finding (THR §2.2): {@link Invocations#ASK_PROMPT} in a fresh session.
     *
     * @param expectations {@link StartupExpectations#ask} with the ask's MCP tools
     */
    public static RunRequest ask(
            AskDirectory directory,
            String model,
            String effort,
            BigDecimal budgetUsd,
            StartupExpectations expectations) {
        return new RunRequest(
                directory, Invocations.ASK_PROMPT, Optional.empty(), model, effort, budgetUsd, expectations, 0);
    }

    /**
     * An explanation of a PR's impacted flows (AI-9): {@link Invocations#EXPLAIN_PROMPT} in a fresh session.
     *
     * @param expectations {@link StartupExpectations#explain} with the explanation's MCP tools
     */
    public static RunRequest explain(
            ExplainDirectory directory,
            String model,
            String effort,
            BigDecimal budgetUsd,
            StartupExpectations expectations) {
        return new RunRequest(
                directory, Invocations.EXPLAIN_PROMPT, Optional.empty(), model, effort, budgetUsd, expectations, 0);
    }

    /** True for an ask, false for a review or an explanation. */
    public boolean isAsk() {
        return directory instanceof AskDirectory;
    }

    /** True for a read-only context run, an ask or an explanation, false for a review. */
    public boolean isContextRun() {
        return directory instanceof ContextWorkspace;
    }

    /** True when the skill expansion is checked: a skill is expected and this is not a resume. */
    public boolean checksExpansion() {
        return expectations.skill().isPresent() && resumeSession.isEmpty();
    }
}
