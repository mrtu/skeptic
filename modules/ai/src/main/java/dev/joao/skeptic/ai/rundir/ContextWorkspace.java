package dev.joao.skeptic.ai.rundir;

import java.nio.file.Path;
import java.util.List;

/**
 * The run directory of a read-only context run: an agent that reads Skeptic's files in {@code work/context/} and the
 * code through the {@code skeptic} MCP server, and answers through that server's tools only. An ask ({@link
 * AskDirectory}, THR §2.2) and an explanation ({@link ExplainDirectory}, AI-9) are its kinds. No {@code repo/} clone,
 * no skill, no shims and no replay: {@code work/} holds only the read-only {@code context/}, and the control files lie
 * outside it.
 *
 * <p>Every kind runs with the same envelope (the read-only settings, {@code --tools Read,Grep,Glob} on {@code work/}
 * only, the strict MCP config) and its own fixed prompt, addendum and context files.
 */
public sealed interface ContextWorkspace extends RunWorkspace permits AskDirectory, ExplainDirectory {
    /** {@code work/context}, the files the addendum calls data. */
    Path context();

    /**
     * Checks the layout every kind shares: every path absolute, every one but the root under the root, {@code
     * context} under {@code work}, and the control files outside {@code work}.
     *
     * @param kind {@code ask} or {@code explain}, for the messages
     * @throws IllegalArgumentException naming the first path that breaks a rule
     */
    static void checkLayout(
            String kind,
            Path root,
            Path work,
            Path config,
            Path control,
            Path context,
            Path settingsFile,
            Path mcpConfigFile,
            Path addendumFile) {
        for (Path p : List.of(root, work, config, control, context, settingsFile, mcpConfigFile, addendumFile)) {
            if (!p.isAbsolute()) {
                throw new IllegalArgumentException(kind + " directory paths must be absolute: " + p);
            }
        }
        for (Path p : List.of(work, config, control, context, settingsFile, mcpConfigFile, addendumFile)) {
            if (!p.normalize().startsWith(root.normalize()) || p.normalize().equals(root.normalize())) {
                throw new IllegalArgumentException(kind + " directory path outside its root: " + p);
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
}
