package dev.joao.skeptic.git;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.git.internal.GitEnv;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Skeptic's main clone at {@code ~/.skeptic/repo}. Never used as an agent working directory.
 * Fetches refs with explicit refspecs and returns pinned SHAs (DESIGN §6.1, §9.1).
 */
public final class MainClone {
    private final ProcessRunner runner;
    private final Path repoPath;
    private final String githubUrl;

    public MainClone(ProcessRunner runner, Path repoPath, String githubUrl) {
        this.runner = runner;
        this.repoPath = repoPath;
        this.githubUrl = githubUrl;
    }

    /**
     * Creates or opens the main clone. If the directory doesn't exist, clones the repository.
     * If it exists but isn't a git repo, throws.
     */
    public void ensureClone() {
        if (!Files.exists(repoPath)) {
            cloneRepo();
        } else if (!Files.exists(repoPath.resolve(".git"))) {
            throw new InfrastructureException("main clone directory exists but is not a git repo: " + repoPath);
        }
    }

    /**
     * Fetches master, the PR head, stack parents if any, and a previous head if given.
     * Returns the pinned SHAs for head and base.
     */
    public FetchResult fetch(PrNumber pr, List<PrNumber> stackParents, Optional<CommitSha> previousHead) {
        ensureClone();

        List<String> refspecs = new ArrayList<>();
        refspecs.add("+refs/heads/master:refs/remotes/origin/master");
        refspecs.add("+refs/pull/" + pr.value() + "/head:refs/pull/" + pr.value() + "/head");

        for (PrNumber parent : stackParents) {
            refspecs.add("+refs/pull/" + parent.value() + "/head:refs/pull/" + parent.value() + "/head");
        }

        previousHead.ifPresent(sha -> refspecs.add("+" + sha.hex() + ":refs/heads/previous-" + pr.value()));

        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("fetch");
        cmd.add("origin");
        cmd.addAll(refspecs);

        ProcessResult result = runner.run(ProcessSpec.of(cmd)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofMinutes(5))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("fetch failed: " + result.stderrText());
        }

        CommitSha head = resolveOrThrow("refs/pull/" + pr.value() + "/head");
        CommitSha masterTip = resolveOrThrow("refs/remotes/origin/master");

        return new FetchResult(head, masterTip);
    }

    /**
     * The result of a fetch: pinned SHAs for the PR head and the base branch tip.
     */
    public record FetchResult(CommitSha head, CommitSha baseTip) {}

    public Path path() {
        return repoPath;
    }

    private void cloneRepo() {
        Path parent = repoPath.getParent();
        if (parent == null) {
            throw new InfrastructureException("repo path has no parent: " + repoPath);
        }

        try {
            Files.createDirectories(parent);
        } catch (Exception e) {
            throw new InfrastructureException("cannot create main clone directory", e);
        }

        ProcessResult result = runner.run(ProcessSpec.of("git", "clone", githubUrl, repoPath.toString())
                .in(parent)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofMinutes(10))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("clone failed: " + result.stderrText());
        }
    }

    private CommitSha resolveOrThrow(String ref) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "rev-parse", "--verify", ref)
                .in(repoPath)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(5))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("cannot resolve " + ref + ": " + result.stderrText());
        }

        String sha = result.stdoutText().strip();
        return CommitSha.of(sha);
    }
}
