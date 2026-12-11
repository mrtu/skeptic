package dev.joao.skeptic.ai.rundir;

import java.nio.file.Path;

/**
 * Paths of a built explanation run directory (AI-9, {@code docs/design/explain-mode.md} §7.1): the layout of an ask
 * ({@link ContextWorkspace}), with {@code work/context/} holding the PR's stories, the changes inside their symbols,
 * the overlay entries and the review's findings and hints.
 *
 * @param root {@code ~/.skeptic/runs/<job-id>}, which holds {@code trace.jsonl}
 * @param work the working directory and the only {@code --add-dir}, read-only for the agent
 * @param config {@code CLAUDE_CONFIG_DIR}, empty
 * @param control settings, {@code mcp.json} and the addendum, outside {@code work/}
 * @param context {@code work/context}, the files the addendum calls data
 */
public record ExplainDirectory(
        Path root,
        Path work,
        Path config,
        Path control,
        Path context,
        Path settingsFile,
        Path mcpConfigFile,
        Path addendumFile)
        implements ContextWorkspace {

    public ExplainDirectory {
        ContextWorkspace.checkLayout(
                "explain", root, work, config, control, context, settingsFile, mcpConfigFile, addendumFile);
    }

    /** The layout under {@code root}, the same as an ask's. */
    public static ExplainDirectory under(Path root) {
        Path work = root.resolve("work");
        Path control = root.resolve("control");
        return new ExplainDirectory(
                root,
                work,
                root.resolve("config"),
                control,
                work.resolve("context"),
                control.resolve("settings.json"),
                control.resolve("mcp.json"),
                control.resolve("addendum.md"));
    }
}
