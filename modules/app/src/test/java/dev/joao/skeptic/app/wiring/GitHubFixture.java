package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * GitHub as sync sees it, for tests of the real app over real git: the fixture repository
 * ({@code fixtures/git/make-repo.sh}) as origin, Skeptic's main clone of it, a fake real {@code gh} serving
 * {@code fixtures/gh/pr101}, and a fake skill whose scripts call {@code gh} the way the real ones do. No network.
 */
final class GitHubFixture {

    static final ProcessRunner RUNNER = ProcessRunners.jdk();

    /** The system directories the agent's PATH ends with, as in the sandbox. */
    static final String SYSTEM_PATH = "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin";

    final Path root;
    final Path origin;
    final Path main;
    final Path skillDir;
    final Path gh;
    private final JsonNode manifest;

    private GitHubFixture(Path root) {
        this.root = root;
        this.origin = root.resolve("origin");
        this.main = root.resolve("main");
        this.skillDir = root.resolve("skill");
        this.gh = root.resolve("real-bin/gh");
        exec(root, "bash", repoRoot().resolve("fixtures/git/make-repo.sh").toString(), origin.toString());
        exec(root, "git", "clone", "-q", origin.toString(), main.toString());
        try {
            this.manifest = new ObjectMapper().readTree(Files.readString(origin.resolve("manifest.json")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        writeFakeGh();
    }

    /** A fresh fixture under a new temporary directory. */
    static GitHubFixture create(String prefix) {
        try {
            return new GitHubFixture(Files.createTempDirectory(prefix).toRealPath());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    CommitSha sha(String key) {
        return CommitSha.of(manifest.get(key).asString());
    }

    /** Points origin's {@code refs/pull/<pr>/head} at {@code sha}, as GitHub does when a PR is pushed to. */
    void pushPr(int pr, CommitSha sha) {
        exec(origin, "git", "update-ref", "refs/pull/" + pr + "/head", sha.hex());
    }

    /**
     * Commits {@code files} (path to content) on top of {@code parent} in a scratch clone and returns the commit. It
     * is pushed nowhere: {@link #pushPr} makes it a PR head.
     */
    CommitSha commit(CommitSha parent, Map<String, String> files, String message) {
        Path work = root.resolve("work-" + parent.shortHex() + "-" + Integer.toHexString(files.hashCode()));
        if (!Files.exists(work)) {
            exec(root, "git", "clone", "-q", "--no-checkout", origin.toString(), work.toString());
        }
        exec(work, "git", "checkout", "-q", "--detach", parent.hex());
        for (Map.Entry<String, String> file : files.entrySet()) {
            write(work.resolve(file.getKey()), file.getValue());
            exec(work, "git", "add", "--", file.getKey());
        }
        exec(
                work,
                "git",
                "-c",
                "user.name=Fixture",
                "-c",
                "user.email=fixture@example.com",
                "commit",
                "-q",
                "-m",
                message);
        CommitSha head = CommitSha.of(exec(work, "git", "rev-parse", "HEAD").strip());
        exec(work, "git", "push", "-q", "origin", head.hex() + ":refs/heads/fixture-" + head.shortHex());
        return head;
    }

    /** Writes an executable script into the fake skill's {@code scripts/}. */
    Path script(String name, String body) {
        Path file = skillDir.resolve("scripts").resolve(name);
        write(file, body);
        executable(file);
        return file;
    }

    /**
     * {@code pr_context.sh} that reads the PR as the real one does and prints the snapshot {@link #snapshot} wrote
     * for PR {@code $1} for {@code --json}, a line of markdown otherwise.
     */
    void prContext() {
        script("pr_context.sh", """
                #!/bin/sh
                gh pr view "$1" --json number,title,headRefOid >/dev/null || exit 3
                case " $* " in
                  *" --json "*) cat %s/"$1".json ;;
                  *) echo "# PR $1" ;;
                esac
                """.formatted(
                        shellQuote(root.resolve("snapshots").toString())));
    }

    /** The snapshot {@code pr_context.sh --json} prints for {@code pr}: these CI checks and review threads. */
    void snapshot(int pr, String ci, String threads) {
        write(root.resolve("snapshots").resolve(pr + ".json"), """
                {"pr": %d, "title": "Fixture PR", "author": "test-author", "state": "OPEN",
                 "url": "https://github.com/netspringio/netspring/pull/%d", "base_ref": "master",
                 "ci": %s, "review_threads": %s, "linear_ids": [], "stack": {"down": []}}
                """.formatted(pr, pr, ci, threads));
    }

    /**
     * {@code rebase_check.sh} that asks {@code gh} for the base branch, as the real one does first, and checks both
     * previous commits exist. It dies like the real one when the base branch can't be read.
     */
    void rebaseCheck() {
        script("rebase_check.sh", """
                #!/bin/sh
                base=$(gh pr view "$1" --json baseRefName -q .baseRefName) || {
                  echo "Could not read the base branch" >&2; exit 2; }
                git rev-parse -q --verify "$3^{commit}" >/dev/null || exit 2
                git rev-parse -q --verify "$5^{commit}" >/dev/null || exit 2
                echo "REBASE_ONLY $base"
                """);
    }

    /**
     * Installs AI-1's replay shim where the run directory builder puts it ({@code <run>/control/bin/gh}) and runs a
     * skill script as the agent does in {@code <run>/repo}, with the shim first on PATH.
     */
    static ProcessResult replay(Path runDir, Path script, String... args) {
        Path controlBin = runDir.resolve("control/bin");
        Path shim = controlBin.resolve("gh");
        try (InputStream template = GitHubFixture.class.getResourceAsStream("/ai/replay/shim.sh")) {
            if (template == null) {
                throw new AssertionError("ai/replay/shim.sh is not on the classpath");
            }
            write(shim, new String(template.readAllBytes(), StandardCharsets.UTF_8).replace("{{CLI}}", "gh"));
            Files.createDirectories(runDir.resolve("work/tmp"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        executable(shim);
        List<String> command = new ArrayList<>(List.of(script.toString()));
        command.addAll(List.of(args));
        return RUNNER.run(ProcessSpec.of(command)
                .env(Map.of(
                        "HOME",
                        runDir.resolve("work").toString(),
                        "PATH",
                        controlBin + ":" + SYSTEM_PATH,
                        "TMPDIR",
                        runDir.resolve("work/tmp").toString(),
                        "GIT_CONFIG_GLOBAL",
                        "/dev/null",
                        "GIT_ALLOW_PROTOCOL",
                        "file"))
                .cleanEnvironment()
                .in(runDir.resolve("repo"))
                .timeout(Duration.ofSeconds(60))
                .build());
    }

    /** The calls the shim could not replay, one JSON line each. */
    static Path misses(Path runDir) {
        return runDir.resolve("work/tmp/replay-misses.jsonl");
    }

    /**
     * A fake real {@code gh} serving {@code fixtures/gh/pr101} for any PR number: {@code pr view} (with
     * {@code -q}), {@code pr list}, {@code api graphql}, {@code auth status}. Anything else fails.
     */
    private void writeFakeGh() {
        Path payloads = repoRoot().resolve("fixtures/gh/pr101");
        write(gh, """
                #!/bin/sh
                F=%s
                case "$1 $2" in
                  "auth status") echo "Logged in to github.com"; exit 0 ;;
                  "pr view")
                    for arg in "$@"; do
                      if [ "$prev" = "-q" ]; then jq -r "$arg" "$F/pr.json"; exit 0; fi
                      prev="$arg"
                    done
                    cat "$F/pr.json"; exit 0 ;;
                  "pr list") echo '[]'; exit 0 ;;
                  "api graphql")
                    echo '{"data":{"repository":{"pullRequest":{"reviewThreads":{"nodes":[],"pageInfo":{"hasNextPage":false,"endCursor":null}}}}}}'
                    exit 0 ;;
                esac
                echo "fake-gh: unhandled: $*" >&2
                exit 1
                """.formatted(shellQuote(payloads.toString())));
        executable(gh);
    }

    String exec(Path dir, String... command) {
        ProcessResult result = RUNNER.run(ProcessSpec.of(List.of(command))
                .in(dir)
                .env(Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"))
                .timeout(Duration.ofSeconds(60))
                .build());
        if (result.exitCode() != 0) {
            throw new AssertionError(List.of(command) + " failed: " + result.stderrText());
        }
        return result.stdoutText();
    }

    static void write(Path file, String content) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void executable(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** Waits until {@code condition} holds. The bound only stops a broken test from hanging the build. */
    static void await(String what, BooleanSupplier condition) {
        long failAfter = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - failAfter > 0) {
                throw new AssertionError("never happened: " + what);
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("fixtures/git/make-repo.sh"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
