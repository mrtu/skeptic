package dev.joao.skeptic.workflows.sync;

import java.nio.file.Path;
import java.util.Optional;

/**
 * Configuration for sync job: CLI paths, skill directory, GitHub repo details and run root.
 *
 * <p>Built by {@code app} wiring from application configuration. Tests pass fake script paths.
 *
 * @param ghPath absolute path to the real {@code gh} CLI
 * @param linearPath absolute path to the real {@code linear} CLI, or absent if not configured
 * @param skillScriptsDir directory containing {@code pr_context.sh} and {@code rebase_check.sh}
 * @param githubRepoUrl GitHub repository URL (e.g. {@code https://github.com/netspringio/netspring})
 * @param mainClonePath absolute path to the main clone
 * @param runBaseDir root directory for per-job run directories
 * @param javaExecutable absolute path to the Java executable for launching the recorder
 * @param recorderClasspath classpath for the recorder launcher
 * @param recorderMainClass fully qualified name of the recorder launcher main class
 */
public record SyncSettings(
        Path ghPath,
        Optional<Path> linearPath,
        Path skillScriptsDir,
        String githubRepoUrl,
        Path mainClonePath,
        Path runBaseDir,
        Path javaExecutable,
        String recorderClasspath,
        String recorderMainClass) {}
