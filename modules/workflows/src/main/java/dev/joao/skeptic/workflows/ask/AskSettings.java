package dev.joao.skeptic.workflows.ask;

import dev.joao.skeptic.workflows.review.ReviewSettings;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Configuration of the {@code ASK} job (finding-threads §2.2, §8), checked when it is made, so a bad property stops the
 * app at start rather than the first reply.
 *
 * @param runBaseDir run directories go to {@code <runBaseDir>/<job id>}, as a review's
 * @param reviewsDir where the PR's review file is, copied byte for byte into {@code context/review.md}
 * @param mcpUrl the MCP endpoint written to {@code control/mcp.json}
 * @param model {@code skeptic.ask.model}, one of {@code allowedModels}
 * @param effort {@code skeptic.ask.effort}, one of {@link ReviewSettings#EFFORTS}
 * @param allowedModels the review's allowed models ({@code skeptic.review.allowed-models})
 * @param budgetUsd {@code skeptic.ask.budget-usd}: one reply's most. A call gets the lesser of this and what remains
 *     under the PR head's cap
 * @param maxDuration {@code skeptic.ask.max-duration}: a reply's longest run time, monotonic, the Mac's sleep not
 *     counted. Also how long its MCP token is valid
 * @param expectedMcpTools the tools {@code system/init} must list for the {@code skeptic} server, exactly: the ask's
 *     set as {@code mcp__skeptic__<name>} ({@code RunDirectories.askMcpTools})
 */
public record AskSettings(
        Path runBaseDir,
        Path reviewsDir,
        String mcpUrl,
        String model,
        String effort,
        Set<String> allowedModels,
        BigDecimal budgetUsd,
        Duration maxDuration,
        List<String> expectedMcpTools) {

    /** The user's choice (finding-threads, Decisions): replies at medium effort. */
    public static final String DEFAULT_EFFORT = "medium";

    /** The user's choice (finding-threads, Decisions): at most 2 USD per reply. */
    public static final BigDecimal DEFAULT_BUDGET_USD = new BigDecimal("2");

    /** A reply's longest run (finding-threads §2.1). */
    public static final Duration DEFAULT_MAX_DURATION = Duration.ofMinutes(5);

    public AskSettings {
        allowedModels = Set.copyOf(allowedModels);
        expectedMcpTools = List.copyOf(expectedMcpTools);
        for (Path path : List.of(runBaseDir, reviewsDir)) {
            if (!path.isAbsolute()) {
                throw new IllegalArgumentException("path must be absolute: " + path);
            }
        }
        if (mcpUrl.isBlank()) {
            throw new IllegalArgumentException("skeptic.ask needs the MCP endpoint");
        }
        if (!allowedModels.contains(model)) {
            throw new IllegalArgumentException(
                    "skeptic.ask.model must be one of skeptic.review.allowed-models " + allowedModels + ": " + model);
        }
        if (!ReviewSettings.EFFORTS.contains(effort)) {
            throw new IllegalArgumentException(
                    "skeptic.ask.effort must be one of " + ReviewSettings.EFFORTS + ": " + effort);
        }
        if (budgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("skeptic.ask.budget-usd must be positive: " + budgetUsd);
        }
        if (maxDuration.isNegative() || maxDuration.isZero()) {
            throw new IllegalArgumentException("skeptic.ask.max-duration must be positive: " + maxDuration);
        }
        if (expectedMcpTools.isEmpty()) {
            throw new IllegalArgumentException("an ask expects the skeptic server's ask tools");
        }
    }

    /**
     * The ask's settings beside a review's: the same run root, reviews directory, MCP endpoint and allowed models, the
     * review's model unless {@code model} names another, and the defaults for what is not given.
     */
    public static AskSettings of(
            ReviewSettings review,
            Optional<String> model,
            Optional<String> effort,
            Optional<BigDecimal> budgetUsd,
            Optional<Duration> maxDuration,
            List<String> expectedMcpTools) {
        return new AskSettings(
                review.runBaseDir(),
                review.reviewsDir(),
                review.mcpUrl(),
                model.orElse(review.model()),
                effort.orElse(DEFAULT_EFFORT),
                review.allowedModels(),
                budgetUsd.orElse(DEFAULT_BUDGET_USD),
                maxDuration.orElse(DEFAULT_MAX_DURATION),
                expectedMcpTools);
    }
}
