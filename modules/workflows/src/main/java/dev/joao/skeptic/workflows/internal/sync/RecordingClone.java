package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The clone the skill scripts are recorded in: a {@code git clone --shared --no-checkout} of the main clone with the
 * pinned refs the scripts read ({@code refs/review/<N>}, {@code refs/remotes/origin/<base>}), the GitHub
 * {@code origin} URL they check, hooks disabled, and <b>no working tree</b> (W1).
 *
 * <p>The scripts run outside the sandbox, and {@code pr_context.sh} renders markdown with {@code python3 -}, which
 * imports from the working directory. A working tree holding PR content would let a PR run code with the user's
 * credentials. The scripts only read refs and objects, so they need no checkout. The review run checks out the head
 * in its own clone, inside the sandbox.
 */
public final class RecordingClone {

    private static final Pattern SAFE_BRANCH = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._/-]*");

    private final ProcessRunner runner;
    private final Path target;
    private final Map<String, String> gitEnvironment;

    public RecordingClone(ProcessRunner runner, Path target, Map<String, String> gitEnvironment) {
        this.runner = runner;
        this.target = target;
        this.gitEnvironment = Map.copyOf(gitEnvironment);
    }

    /** A conservative subset of git-check-ref-format, as in {@code JobClone}. */
    public static boolean isSafeBranchName(String name) {
        return SAFE_BRANCH.matcher(name).matches()
                && !name.contains("..")
                && !name.contains("//")
                && !name.contains("@{")
                && !name.endsWith("/")
                && !name.endsWith(".lock");
    }

    public void create(
            Path mainClone, String githubUrl, PrNumber pr, String baseBranch, CommitSha head, CommitSha baseTip) {
        if (!isSafeBranchName(baseBranch)) {
            throw new IllegalArgumentException("unsafe base branch name: " + baseBranch);
        }
        Path parent = target.getParent();
        if (parent == null) {
            throw new InfrastructureException("recording clone has no parent directory: " + target);
        }
        git(parent, "clone", "--quiet", "--shared", "--no-checkout", mainClone.toString(), target.toString());
        git(target, "config", "core.hooksPath", "/dev/null");
        git(target, "config", "remote.origin.url", githubUrl);
        git(target, "update-ref", "refs/review/" + pr.value(), head.hex());
        git(target, "update-ref", "refs/remotes/origin/" + baseBranch, baseTip.hex());
        requireNoWorkingTree(target);
    }

    /**
     * Fails unless {@code dir} holds nothing but {@code .git}: a skill script must never run next to PR content. A
     * missing directory holds nothing (the process start fails on it anyway).
     */
    public static void requireNoWorkingTree(Path dir) {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            List<String> names = entries.map(p -> String.valueOf(p.getFileName()))
                    .filter(name -> !name.equals(".git"))
                    .sorted()
                    .toList();
            if (!names.isEmpty()) {
                throw new InfrastructureException(
                        "refusing to run the skill scripts in " + dir + ", which holds files: " + names);
            }
        } catch (IOException e) {
            throw new InfrastructureException("cannot list " + dir, e);
        }
    }

    private void git(Path directory, String... args) {
        List<String> command = Stream.concat(Stream.of("git"), Stream.of(args)).toList();
        ProcessResult result = runner.run(ProcessSpec.of(command)
                .in(directory)
                .env(gitEnvironment)
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(60))
                .build());
        if (!result.succeeded()) {
            throw new InfrastructureException(String.join(" ", command) + " failed: " + result.stderrText());
        }
    }
}
