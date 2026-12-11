package dev.joao.skeptic.ai.rundir;

import java.nio.file.Path;

/**
 * Paths in a successfully built run directory.
 *
 * <p>All paths are absolute. The directory structure follows DESIGN §7.2.
 *
 * @param repo the repository clone directory (working directory for {@code claude})
 * @param work the work directory (writable, contains {@code review/}, {@code tmp/})
 * @param config the config directory ({@code CLAUDE_CONFIG_DIR}, contains {@code skills/})
 * @param control the control directory (read-only to agent, contains settings and replay data)
 * @param settingsFile the {@code settings.json} file path
 * @param mcpConfigFile the {@code mcp.json} file path
 * @param addendumFile the {@code addendum.md} file path
 * @param reviewsDir the directory where review files are written
 * @param skillSha256 the SHA-256 hash of the skill copy (stable order over files)
 */
public record RunDirectory(
        Path repo,
        Path work,
        Path config,
        Path control,
        Path settingsFile,
        Path mcpConfigFile,
        Path addendumFile,
        Path reviewsDir,
        String skillSha256)
        implements RunWorkspace {
    public RunDirectory {
        if (!repo.isAbsolute()) {
            throw new IllegalArgumentException("repo must be absolute: " + repo);
        }
        if (!work.isAbsolute()) {
            throw new IllegalArgumentException("work must be absolute: " + work);
        }
        if (!config.isAbsolute()) {
            throw new IllegalArgumentException("config must be absolute: " + config);
        }
        if (!control.isAbsolute()) {
            throw new IllegalArgumentException("control must be absolute: " + control);
        }
        if (!settingsFile.isAbsolute()) {
            throw new IllegalArgumentException("settingsFile must be absolute: " + settingsFile);
        }
        if (!mcpConfigFile.isAbsolute()) {
            throw new IllegalArgumentException("mcpConfigFile must be absolute: " + mcpConfigFile);
        }
        if (!addendumFile.isAbsolute()) {
            throw new IllegalArgumentException("addendumFile must be absolute: " + addendumFile);
        }
        if (!reviewsDir.isAbsolute()) {
            throw new IllegalArgumentException("reviewsDir must be absolute: " + reviewsDir);
        }
    }

    /** The parent of {@code repo/}, {@code work/}, {@code config/} and {@code control/}. */
    @Override
    public Path root() {
        Path parent = repo.getParent();
        if (parent == null) {
            throw new IllegalStateException("repo has no parent: " + repo);
        }
        return parent;
    }
}
