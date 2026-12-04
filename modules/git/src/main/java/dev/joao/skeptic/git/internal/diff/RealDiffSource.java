package dev.joao.skeptic.git.internal.diff;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.git.internal.GitEnv;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link DiffSource} implementation using git diff.
 */
public final class RealDiffSource implements DiffSource {
    private final ProcessRunner runner;
    private final Path repoPath;
    private final GitObjects objects;

    public RealDiffSource(ProcessRunner runner, Path repoPath, GitObjects objects) {
        this.runner = runner;
        this.repoPath = repoPath;
        this.objects = objects;
    }

    @Override
    public PrDiff diff(CommitSha base, CommitSha head) {
        CommitSha mergeBase = objects.mergeBase(base, head)
                .orElseThrow(() ->
                        new IllegalArgumentException("commits share no history: " + base.hex() + " " + head.hex()));

        return run(mergeBase, head, mergeBase.hex() + "..." + head.hex());
    }

    /**
     * The direct diff from {@code from} to {@code to}, without a merge base. Line mapping needs this: after a
     * force-push the old head is not an ancestor of the new one.
     *
     * @throws IllegalArgumentException when either commit is unknown
     */
    public PrDiff between(CommitSha from, CommitSha to) {
        return run(from, to, from.hex(), to.hex());
    }

    private PrDiff run(CommitSha from, CommitSha to, String... revisions) {
        List<String> command = new ArrayList<>(
                List.of("git", "diff", "--no-color", "--no-ext-diff", "--no-textconv", "-M", "--full-index"));
        command.addAll(List.of(revisions));
        command.add("--");
        ProcessResult result = runner.run(ProcessSpec.of(command)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (!result.succeeded()) {
            throw new IllegalArgumentException("git diff failed: " + result.stderrText());
        }

        return UnifiedDiffParser.parse(from, to, result.stdoutText());
    }
}
