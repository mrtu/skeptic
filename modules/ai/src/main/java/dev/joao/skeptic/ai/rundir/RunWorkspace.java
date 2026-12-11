package dev.joao.skeptic.ai.rundir;

import java.nio.file.Path;

/**
 * A prepared run directory the runner launches {@code claude} in: a review's ({@link RunDirectory}) or an ask's
 * ({@link AskDirectory}). Every path is absolute.
 */
public sealed interface RunWorkspace permits RunDirectory, AskDirectory {
    /** The run root, {@code ~/.skeptic/runs/<job-id>}, which holds {@code trace.jsonl}. */
    Path root();

    /** The directory the agent works in. */
    Path work();

    /** {@code CLAUDE_CONFIG_DIR}. */
    Path config();

    /** Skeptic's own files, outside every directory the agent is given. */
    Path control();

    Path settingsFile();

    Path mcpConfigFile();

    Path addendumFile();
}
