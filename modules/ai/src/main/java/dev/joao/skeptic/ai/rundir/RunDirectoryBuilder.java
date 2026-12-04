package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.core.git.GitObjects;
import java.time.Clock;

/**
 * Builds a run directory for a headless AI review job.
 *
 * <p>Creates the directory structure, settings, MCP configuration, skill copy and addendum as
 * specified in DESIGN §7.2-7.5. Validates the generated settings against the schema.
 *
 * <p>Implementation: {@link dev.joao.skeptic.ai.internal.rundir.RunDirectoryBuilderImpl}.
 */
public interface RunDirectoryBuilder {
    /**
     * Builds a run directory from the given specification.
     *
     * <p>Returns {@link RunDirectoryResult.Invalid} if the generated settings fail schema
     * validation, or if any file operation fails. Never launches a job with invalid settings.
     *
     * @param spec the run specification
     * @param gitObjects access to CLAUDE.md files at the merge-base
     * @param clock for timestamping the addendum
     * @return the result, either {@link RunDirectoryResult.Valid} or {@link
     *     RunDirectoryResult.Invalid}
     */
    RunDirectoryResult build(RunSpec spec, GitObjects gitObjects, Clock clock);
}
