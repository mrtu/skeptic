package dev.joao.skeptic.git.internal;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds a real git repository from a {@link RepoSpec} for testing. Each commit is created with
 * deterministic metadata and the resulting SHAs are returned.
 */
public final class RepoBuilder {
    private final Path repoPath;
    private final ProcessRunner runner = ProcessRunners.jdk();
    private final Map<String, CommitSha> shas = new LinkedHashMap<>();

    private RepoBuilder(Path repoPath) {
        this.repoPath = repoPath;
    }

    public static RepoBuilder at(Path repoPath) {
        return new RepoBuilder(repoPath);
    }

    public Map<String, CommitSha> build(RepoSpec spec) throws IOException, InterruptedException {
        initRepo();

        for (RepoSpec.CommitSpec commit : spec.commits()) {
            CommitSha sha = createCommit(commit);
            shas.put(commit.name(), sha);
        }

        for (Map.Entry<String, String> ref : spec.refs().entrySet()) {
            CommitSha sha = shas.get(ref.getValue());
            if (sha == null) {
                throw new IllegalArgumentException("unknown commit for ref " + ref.getKey() + ": " + ref.getValue());
            }
            updateRef(ref.getKey(), sha);
        }

        return Map.copyOf(shas);
    }

    private void initRepo() throws IOException {
        Files.createDirectories(repoPath);
        exec("git", "init", "-q", "--initial-branch=master");
        exec("git", "config", "user.name", "Test User");
        exec("git", "config", "user.email", "test@example.com");
        exec("git", "config", "commit.gpgsign", "false");
    }

    private CommitSha createCommit(RepoSpec.CommitSpec commit) throws IOException {
        // Checkout parents if any
        if (!commit.parents().isEmpty()) {
            CommitSha parent = shas.get(commit.parents().getFirst());
            if (parent == null) {
                throw new IllegalArgumentException(
                        "unknown parent: " + commit.parents().getFirst());
            }
            try {
                exec("git", "checkout", "-q", parent.hex());
            } catch (Exception e) {
                // First commit, no checkout needed
            }
        }

        // Clear the working tree (except .git)
        clearWorkingTree();

        // Write the tree: a link (120000) points at its content, a submodule (160000) is its content's commit
        Map<String, String> submodules = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : commit.tree().entrySet()) {
            Path filePath = repoPath.resolve(entry.getKey());
            Files.createDirectories(filePath.getParent());
            String mode = commit.modes().getOrDefault(entry.getKey(), "100644");
            switch (mode) {
                case "120000" -> Files.createSymbolicLink(filePath, Path.of(entry.getValue()));
                case "160000" -> submodules.put(entry.getKey(), entry.getValue());
                default -> {
                    Files.write(filePath, entry.getValue().getBytes(StandardCharsets.UTF_8));
                    if (mode.equals("100755")) {
                        filePath.toFile().setExecutable(true);
                    }
                }
            }
        }

        // Add and commit
        exec("git", "add", "-A");
        submodules.forEach(
                (path, sha) -> exec("git", "update-index", "--add", "--cacheinfo", "160000," + sha + "," + path));

        // Create commit with deterministic date using environment
        Map<String, String> env = Map.of(
                "GIT_AUTHOR_DATE", "2026-01-01T10:00:00Z",
                "GIT_COMMITTER_DATE", "2026-01-01T10:00:00Z",
                "GIT_CONFIG_GLOBAL", "/dev/null",
                "GIT_CONFIG_NOSYSTEM", "1");

        ProcessResult result =
                runner.run(ProcessSpec.of("git", "commit", "-m", "commit " + commit.name(), "--allow-empty")
                        .in(repoPath)
                        .env(env)
                        .timeout(Duration.ofSeconds(10))
                        .build());

        if (!result.succeeded()) {
            throw new RuntimeException("commit failed: " + result.stderrText());
        }

        // Get the commit SHA
        String shaHex = execCapture("git", "rev-parse", "HEAD").strip();
        return CommitSha.of(shaHex);
    }

    private void clearWorkingTree() throws IOException {
        try (var stream = Files.walk(repoPath)) {
            stream.filter(p -> !p.equals(repoPath))
                    .filter(p -> !p.startsWith(repoPath.resolve(".git")))
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            throw new RuntimeException(e);
                        }
                    });
        }
    }

    private void updateRef(String ref, CommitSha sha) {
        exec("git", "update-ref", ref, sha.hex());
    }

    private void exec(String... args) {
        Map<String, String> env = Map.of(
                "GIT_CONFIG_GLOBAL", "/dev/null",
                "GIT_CONFIG_NOSYSTEM", "1");

        ProcessResult result = runner.run(ProcessSpec.of(args)
                .in(repoPath)
                .env(env)
                .timeout(Duration.ofSeconds(10))
                .build());

        if (!result.succeeded()) {
            throw new RuntimeException(String.join(" ", args) + " failed: " + result.stderrText());
        }
    }

    private String execCapture(String... args) {
        Map<String, String> env = Map.of(
                "GIT_CONFIG_GLOBAL", "/dev/null",
                "GIT_CONFIG_NOSYSTEM", "1");

        ProcessResult result = runner.run(ProcessSpec.of(args)
                .in(repoPath)
                .env(env)
                .timeout(Duration.ofSeconds(10))
                .build());

        if (!result.succeeded()) {
            throw new RuntimeException(String.join(" ", args) + " failed: " + result.stderrText());
        }

        return result.stdoutText();
    }
}
