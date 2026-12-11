package dev.joao.skeptic.ai.rundir;

/**
 * Builds the run directory of an explanation (AI-9): {@code control/} with the read-only settings an ask has,
 * {@code mcp.json} holding the explain token and the explanation's addendum, an empty {@code config/}, and
 * {@code work/context/} with {@code stories.md}, {@code changes.md}, {@code overlay.md} and {@code review.md}. No
 * {@code repo/}, no skill, no shims, no replay. {@code work/} is read-only for the agent, in the settings and on disk.
 *
 * <p>Implementation: {@code internal.rundir.ExplainDirectoryBuilderImpl}, from {@link RunDirectories#explainBuilder}.
 */
public interface ExplainDirectoryBuilder {
    /**
     * Builds the directory. Never throws for a bad spec or a file problem: settings that fail the schema or a write
     * that fails give {@link ExplainDirectoryResult.Invalid}, and the explanation must not launch.
     */
    ExplainDirectoryResult build(ExplainSpec spec);
}
