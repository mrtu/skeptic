package dev.joao.skeptic.workflows.review;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Configuration of the review job.
 *
 * @param runBaseDir run directories go to {@code <runBaseDir>/<job id>} (DESIGN §7.2)
 * @param skillDir the user's {@code code-review} skill. It is copied into the run, and its own
 *     {@code scripts/review_lint.py} lints the result: Skeptic never runs the copy (DESIGN §14.2)
 * @param reviewsDir where review files are promoted to ({@code pr-analysis/})
 * @param mainClone Skeptic's main clone, the source of the per-job clone
 * @param githubUrl the {@code origin} URL kept in the per-job clone
 * @param mcpUrl the MCP endpoint written to {@code control/mcp.json}
 * @param model the model of review runs when the job's params name none
 * @param effort the effort of review runs when the job's params name none, one of {@link #EFFORTS}
 * @param allowedModels the models a job's params may choose. Always contains {@code model}
 * @param typeBudgetUsd the per-type budget of a review call (DESIGN §5.6: 20 USD). A call gets the lesser of this
 *     and what remains under the PR cap
 * @param tokenValidity how long each MCP token of the job is valid: the maximum duration of one call. The repair and
 *     each resume get a fresh token
 * @param featureKeys feature keys whose MCP tools the addendum advertises
 * @param expectedMcpTools tools {@code system/init} must list for the {@code skeptic} server
 */
public record ReviewSettings(
        Path runBaseDir,
        Path skillDir,
        Path reviewsDir,
        Path mainClone,
        String githubUrl,
        String mcpUrl,
        String model,
        String effort,
        Set<String> allowedModels,
        BigDecimal typeBudgetUsd,
        Duration tokenValidity,
        Set<String> featureKeys,
        List<String> expectedMcpTools) {

    /** The per-type default of a review call (DESIGN §5.6). */
    public static final BigDecimal DEFAULT_TYPE_BUDGET = new BigDecimal("20");

    /** The {@code --effort} values {@code claude} accepts, and so the ones a job's params may name. */
    public static final List<String> EFFORTS = List.of("low", "medium", "high", "xhigh", "max");

    public ReviewSettings {
        featureKeys = Set.copyOf(featureKeys);
        expectedMcpTools = List.copyOf(expectedMcpTools);
        if (!allowedModels.contains(model)) {
            java.util.Set<String> all = new java.util.LinkedHashSet<>(allowedModels);
            all.add(model);
            allowedModels = all;
        }
        allowedModels = Set.copyOf(allowedModels);
        for (Path path : List.of(runBaseDir, skillDir, reviewsDir, mainClone)) {
            if (!path.isAbsolute()) {
                throw new IllegalArgumentException("path must be absolute: " + path);
            }
        }
        if (!EFFORTS.contains(effort)) {
            throw new IllegalArgumentException("effort must be one of " + EFFORTS + ": " + effort);
        }
        if (typeBudgetUsd.signum() <= 0) {
            throw new IllegalArgumentException("type budget must be positive: " + typeBudgetUsd);
        }
        if (tokenValidity.isNegative() || tokenValidity.isZero()) {
            throw new IllegalArgumentException("token validity must be positive: " + tokenValidity);
        }
    }
}
