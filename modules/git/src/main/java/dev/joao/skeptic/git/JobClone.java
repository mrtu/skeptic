package dev.joao.skeptic.git;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.git.internal.GitEnv;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A per-job {@code git clone --shared} from the main clone, with pinned refs and no agent
 * configuration (DESIGN §6.1, §7.2).
 */
public final class JobClone {
    private static final Pattern SAFE_BRANCH = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._/-]*");

    private final ProcessRunner runner;
    private final Path targetDir;
    private final Path mainClonePath;
    private final String githubUrl;

    public JobClone(ProcessRunner runner, Path targetDir, Path mainClonePath, String githubUrl) {
        this.runner = runner;
        this.targetDir = targetDir;
        this.mainClonePath = mainClonePath;
        this.githubUrl = githubUrl;
    }

    /**
     * Creates the job clone:
     * - {@code git clone --shared --no-checkout} from the main clone
     * - Sets {@code refs/review/<N>} to the pinned head
     * - Sets {@code refs/remotes/origin/<base>} to the pinned base tip
     * - Sets {@code origin} URL to the GitHub URL
     * - Checks out the head
     * - Deletes {@code .claude/} and {@code .mcp.json}
     * - Disables hooks via {@code core.hooksPath=/dev/null}
     */
    public void create(PrNumber pr, String baseBranch, CommitSha head, CommitSha baseTip) {
        if (!isSafeBranchName(baseBranch)) {
            throw new IllegalArgumentException("unsafe base branch name: " + baseBranch);
        }
        cloneShared();
        disableHooks();
        setOriginUrl();
        createRefs(pr, baseBranch, head, baseTip);
        checkout(head);
        removeAgentConfig();
    }

    private void cloneShared() {
        Path parent = targetDir.getParent();
        if (parent == null) {
            throw new InfrastructureException("target directory has no parent: " + targetDir);
        }

        ProcessResult result = runner.run(ProcessSpec.of(
                        "git", "clone", "--shared", "--no-checkout", mainClonePath.toString(), targetDir.toString())
                .in(parent)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("shared clone failed: " + result.stderrText());
        }
    }

    private void disableHooks() {
        runGitConfig("core.hooksPath", "/dev/null");
    }

    private void setOriginUrl() {
        runGitConfig("remote.origin.url", githubUrl);
    }

    private void runGitConfig(String key, String value) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "config", key, value)
                .in(targetDir)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(5))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("git config " + key + " failed: " + result.stderrText());
        }
    }

    private void createRefs(PrNumber pr, String baseBranch, CommitSha head, CommitSha baseTip) {
        updateRef("refs/review/" + pr.value(), head);
        updateRef("refs/remotes/origin/" + baseBranch, baseTip);
    }

    private void updateRef(String ref, CommitSha sha) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "update-ref", ref, sha.hex())
                .in(targetDir)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(5))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("update-ref " + ref + " failed: " + result.stderrText());
        }
    }

    private void checkout(CommitSha head) {
        ProcessResult result = runner.run(ProcessSpec.of("git", "checkout", head.hex())
                .in(targetDir)
                .env(GitEnv.secure())
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(30))
                .build());

        if (!result.succeeded()) {
            throw new InfrastructureException("checkout failed: " + result.stderrText());
        }
    }

    /** A conservative subset of git-check-ref-format: no leading dash, no "..", no "@{", no empty components. */
    static boolean isSafeBranchName(String name) {
        return SAFE_BRANCH.matcher(name).matches()
                && !name.contains("..")
                && !name.contains("//")
                && !name.endsWith("/")
                && !name.endsWith(".lock")
                && !name.startsWith("/");
    }

    private void removeAgentConfig() {
        deleteIfExists(targetDir.resolve(".claude"));
        deleteIfExists(targetDir.resolve(".mcp.json"));
    }

    private void deleteIfExists(Path path) {
        try {
            // Never follow a symlink: a PR can commit .claude as a link to a directory outside the clone
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                deleteRecursively(path);
            } else {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new InfrastructureException("cannot delete " + path, e);
        }
    }

    private void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        try (var stream = Files.walk(dir)) {
            List<Path> paths = stream.sorted((a, b) -> b.compareTo(a)).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        }
    }
}
