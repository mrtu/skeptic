package dev.joao.skeptic.ai.rundir;

import java.nio.file.Path;
import java.util.List;

/**
 * Paths of a built ask run directory (THR §2.2). Narrower than a review's: no {@code repo/} clone, no skill in
 * {@code config/}, no shims or replay in {@code control/}, and {@code work/} holds only the read-only
 * {@code context/} files. Every path is absolute, and every one but the root lies under the root.
 *
 * @param root {@code ~/.skeptic/runs/<job-id>}, which holds {@code trace.jsonl}
 * @param work the working directory and the only {@code --add-dir}, read-only for the agent
 * @param config {@code CLAUDE_CONFIG_DIR}, empty
 * @param control settings, {@code mcp.json} and the addendum, outside {@code work/}
 * @param context {@code work/context}, the files the addendum calls data
 */
public record AskDirectory(
        Path root,
        Path work,
        Path config,
        Path control,
        Path context,
        Path settingsFile,
        Path mcpConfigFile,
        Path addendumFile)
        implements RunWorkspace {

    public AskDirectory {
        for (Path p : List.of(root, work, config, control, context, settingsFile, mcpConfigFile, addendumFile)) {
            if (!p.isAbsolute()) {
                throw new IllegalArgumentException("ask directory paths must be absolute: " + p);
            }
        }
        for (Path p : List.of(work, config, control, context, settingsFile, mcpConfigFile, addendumFile)) {
            if (!p.normalize().startsWith(root.normalize()) || p.normalize().equals(root.normalize())) {
                throw new IllegalArgumentException("ask directory path outside its root: " + p);
            }
        }
        if (!context.normalize().startsWith(work.normalize())) {
            throw new IllegalArgumentException("context must be under work: " + context);
        }
        for (Path p : List.of(settingsFile, mcpConfigFile, addendumFile)) {
            if (p.normalize().startsWith(work.normalize())) {
                throw new IllegalArgumentException("control files must be outside work: " + p);
            }
        }
    }

    /** The layout of THR §2.2 under {@code root}. */
    public static AskDirectory under(Path root) {
        Path work = root.resolve("work");
        Path control = root.resolve("control");
        return new AskDirectory(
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
