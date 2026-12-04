package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.nio.file.Path;
import java.util.Set;

/**
 * Specification for building a run directory.
 *
 * @param pr the pull request number
 * @param head the pinned head commit
 * @param mergeBase the merge-base commit
 * @param runRoot the root directory for this run (absolute path under {@code
 *     ~/.skeptic/runs/<job-id>})
 * @param skillSourceDir the source directory for the code-review skill (absolute path)
 * @param mcpUrl the MCP server URL (e.g., {@code http://127.0.0.1:7779/mcp})
 * @param mcpToken the bearer token for MCP authentication
 * @param enabledFeatureKeys feature keys to enable (e.g., {@code core}, {@code navigation}, {@code
 *     impact}, {@code overlay})
 * @param factsSummary the facts summary text to include in the addendum
 * @param effort the effort level for the review (e.g., {@code xhigh})
 */
public record RunSpec(
        PrNumber pr,
        CommitSha head,
        CommitSha mergeBase,
        Path runRoot,
        Path skillSourceDir,
        String mcpUrl,
        String mcpToken,
        Set<String> enabledFeatureKeys,
        String factsSummary,
        String effort) {
    public RunSpec {
        if (!runRoot.isAbsolute()) {
            throw new IllegalArgumentException("runRoot must be absolute: " + runRoot);
        }
        if (!skillSourceDir.isAbsolute()) {
            throw new IllegalArgumentException("skillSourceDir must be absolute: " + skillSourceDir);
        }
    }
}
