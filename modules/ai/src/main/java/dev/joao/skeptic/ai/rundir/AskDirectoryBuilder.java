package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.core.git.GitObjects;

/**
 * Builds the run directory of an agent's turn on one finding (THR §2.2): {@code control/} with the settings,
 * {@code mcp.json} holding the ask token and the addendum, an empty {@code config/}, and {@code work/context/} with
 * {@code finding.md}, {@code code.md}, {@code thread.md} and {@code review.md}. No {@code repo/}, no skill, no shims,
 * no replay. {@code work/} is read-only for the agent, in the settings and on disk.
 *
 * <p>Implementation: {@code internal.rundir.AskDirectoryBuilderImpl}, from {@link RunDirectories#askBuilder}.
 */
public interface AskDirectoryBuilder {
    /**
     * Builds the directory. Never throws for a bad spec or a file problem: settings that fail the schema, a review
     * file that is a link or too large, or a write that fails give {@link AskDirectoryResult.Invalid}, and the ask
     * must not launch.
     *
     * @param git reads the code around the anchors, at the spec's head and base only
     */
    AskDirectoryResult build(AskSpec spec, GitObjects git);
}
