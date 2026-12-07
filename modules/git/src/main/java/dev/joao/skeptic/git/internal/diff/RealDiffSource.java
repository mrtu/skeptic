package dev.joao.skeptic.git.internal.diff;

import dev.joao.skeptic.core.InfrastructureException;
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
 * {@link DiffSource} implementation using git diff. Unknown commits and commits without a merge base are an
 * {@link UnknownCommitException}. A diff that times out, fails otherwise or exceeds the output cap is an
 * {@link InfrastructureException}, and output git should never print is an {@link IllegalStateException}.
 */
public final class RealDiffSource implements DiffSource {
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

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
                .orElseThrow(
                        () -> new UnknownCommitException("commits share no history: " + base.hex() + " " + head.hex()));

        return run(mergeBase, head, mergeBase.hex() + "..." + head.hex());
    }

    /**
     * The direct diff from {@code from} to {@code to}, without a merge base. Line mapping needs this: after a
     * force-push the old head is not an ancestor of the new one.
     *
     * @throws UnknownCommitException when either commit is unknown
     */
    public PrDiff between(CommitSha from, CommitSha to) {
        return run(from, to, from.hex(), to.hex());
    }

    private PrDiff run(CommitSha from, CommitSha to, String... revisions) {
        List<String> command = new ArrayList<>(List.of(
                "git",
                "diff",
                "--no-color",
                "--no-ext-diff",
                "--no-textconv",
                "-M",
                "--full-index",
                // the parser relies on a/ and b/, whatever diff.noprefix or diff.mnemonicPrefix say
                "--src-prefix=a/",
                "--dst-prefix=b/"));
        command.addAll(List.of(revisions));
        command.add("--");
        ProcessResult result = runner.run(ProcessSpec.of(command)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(TIMEOUT)
                .build());

        if (result.timedOut()) {
            throw new InfrastructureException(
                    "git diff timed out after " + TIMEOUT + ": " + String.join(" ", revisions));
        }
        if (result.truncated()) {
            throw new InfrastructureException("git diff output is over the cap: " + String.join(" ", revisions));
        }
        if (!result.succeeded()) {
            for (CommitSha sha : List.of(from, to)) {
                if (!exists(sha)) {
                    throw new UnknownCommitException("unknown commit " + sha.hex());
                }
            }
            throw new InfrastructureException(
                    "git diff failed: " + result.stderrText().strip());
        }

        return UnifiedDiffParser.parse(from, to, result.stdoutText());
    }

    private boolean exists(CommitSha sha) {
        return runner.run(ProcessSpec.of("git", "cat-file", "-e", sha.hex() + "^{commit}")
                        .in(repoPath)
                        .env(GitEnv.secure())
                        .cleanEnvironment()
                        .timeout(Duration.ofSeconds(10))
                        .build())
                .succeeded();
    }
}
