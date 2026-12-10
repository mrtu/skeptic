package dev.joao.skeptic.git;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.git.internal.RealGitObjects;
import dev.joao.skeptic.git.internal.diff.RealDiffSource;
import dev.joao.skeptic.git.internal.mapping.RealLineMapper;
import java.nio.file.Path;

/**
 * Public entry point for the git module. Provides {@link GitObjects}, {@link DiffSource},
 * and {@link LineMapper} over Skeptic's main clone, and factories for {@link MainClone}
 * and {@link JobClone}.
 */
public final class GitModule {
    private final ProcessRunner runner;

    public GitModule(ProcessRunner runner) {
        this.runner = runner;
    }

    /**
     * Returns a {@link GitObjects} implementation over the given repository path.
     */
    public GitObjects objects(Path repoPath) {
        return new RealGitObjects(runner, repoPath);
    }

    /**
     * Returns a {@link DiffSource} implementation over the given repository path.
     */
    public DiffSource diffs(Path repoPath) {
        GitObjects objects = objects(repoPath);
        return new RealDiffSource(runner, repoPath, objects);
    }

    /**
     * A {@link DiffSource} over the repository that reads blobs through {@code objects}, so closing those objects
     * closes every reader the two hold (wave M3b review, N20-7).
     */
    public DiffSource diffs(Path repoPath, GitObjects objects) {
        return new RealDiffSource(runner, repoPath, objects);
    }

    /**
     * Returns a {@link LineMapper} implementation over the given repository path.
     */
    public LineMapper lines(Path repoPath) {
        GitObjects objects = objects(repoPath);
        return new RealLineMapper(new RealDiffSource(runner, repoPath, objects), objects);
    }

    /**
     * Creates a {@link MainClone} manager for the given repository path and GitHub URL.
     */
    public MainClone mainClone(Path repoPath, String githubUrl) {
        return new MainClone(runner, repoPath, githubUrl);
    }

    /**
     * Creates a {@link JobClone} builder for the given target directory, main clone path, and GitHub URL.
     */
    public JobClone jobClone(Path targetDir, Path mainClonePath, String githubUrl) {
        return new JobClone(runner, targetDir, mainClonePath, githubUrl);
    }
}
