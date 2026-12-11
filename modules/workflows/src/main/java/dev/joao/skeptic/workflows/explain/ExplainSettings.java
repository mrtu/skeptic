package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.workflows.review.ReviewSettings;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Configuration of the {@code EXPLAIN} job (AI-9, explain-mode §7.1), checked when it is made, so a bad property stops
 * the app at start rather than the first explanation.
 *
 * @param runBaseDir run directories go to {@code <runBaseDir>/<job id>}, as a review's
 * @param mcpUrl the MCP endpoint written to {@code control/mcp.json}
 * @param model {@code skeptic.explain.model}, one of {@code allowedModels}
 * @param effort {@code skeptic.explain.effort}, one of {@link ReviewSettings#EFFORTS}
 * @param allowedModels the review's allowed models ({@code skeptic.review.allowed-models})
 * @param budgetUsd {@code skeptic.explain.budget-usd}: one explanation's most. A call gets the lesser of this and what
 *     remains under the PR head's cap
 * @param maxDuration {@code skeptic.explain.max-duration}: an explanation's longest run time, monotonic, the Mac's
 *     sleep not counted. Also how long its MCP token is valid
 * @param expectedMcpTools the tools {@code system/init} must list for the {@code skeptic} server, exactly: the
 *     explanation's set as {@code mcp__skeptic__<name>} ({@code RunDirectories.explainMcpTools})
 */
public record ExplainSettings(
        Path runBaseDir,
        String mcpUrl,
        String model,
        String effort,
        Set<String> allowedModels,
        BigDecimal budgetUsd,
        Duration maxDuration,
        List<String> expectedMcpTools) {

    /** The user's choice (explain-mode §7.1): medium effort. */
    public static final String DEFAULT_EFFORT = "medium";

    /** The user's choice (explain-mode §7.1): at most 5 USD per explanation. */
    public static final BigDecimal DEFAULT_BUDGET_USD = new BigDecimal("5");

    /** An explanation's longest run: every story of a PR, read through the tools. */
    public static final Duration DEFAULT_MAX_DURATION = Duration.ofMinutes(15);

    public ExplainSettings {
        allowedModels = Set.copyOf(allowedModels);
        expectedMcpTools = List.copyOf(expectedMcpTools);
        if (!runBaseDir.isAbsolute()) {
            throw new IllegalArgumentException("path must be absolute: " + runBaseDir);
        }
        if (mcpUrl.isBlank()) {
            throw new IllegalArgumentException("skeptic.explain needs the MCP endpoint");
        }
        if (!allowedModels.contains(model)) {
            throw new IllegalArgumentException("skeptic.explain.model must be one of skeptic.review.allowed-models "
                    + allowedModels + ": " + model);
        }
        if (!ReviewSettings.EFFORTS.contains(effort)) {
            throw new IllegalArgumentException(
                    "skeptic.explain.effort must be one of " + ReviewSettings.EFFORTS + ": " + effort);
        }
        if (budgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("skeptic.explain.budget-usd must be positive: " + budgetUsd);
        }
        if (maxDuration.isNegative() || maxDuration.isZero()) {
            throw new IllegalArgumentException("skeptic.explain.max-duration must be positive: " + maxDuration);
        }
        if (expectedMcpTools.isEmpty()) {
            throw new IllegalArgumentException("an explanation expects the skeptic server's explain tools");
        }
    }

    /**
     * The settings beside a review's: the same run root, MCP endpoint and allowed models, the review's model unless
     * {@code model} names another, and the defaults for what is not given.
     */
    public static ExplainSettings of(
            ReviewSettings review,
            Optional<String> model,
            Optional<String> effort,
            Optional<BigDecimal> budgetUsd,
            Optional<Duration> maxDuration,
            List<String> expectedMcpTools) {
        return new ExplainSettings(
                review.runBaseDir(),
                review.mcpUrl(),
                model.orElse(review.model()),
                effort.orElse(DEFAULT_EFFORT),
                review.allowedModels(),
                budgetUsd.orElse(DEFAULT_BUDGET_USD),
                maxDuration.orElse(DEFAULT_MAX_DURATION),
                expectedMcpTools);
    }
}
