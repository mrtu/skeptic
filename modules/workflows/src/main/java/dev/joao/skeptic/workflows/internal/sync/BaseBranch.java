package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Pins the tip of a PR's real base branch in the main clone (W4). {@code MainClone.fetch} fetches only master, so a
 * stacked PR based on another branch would get master's tip, and its merge-base, diff and facts would cover the
 * whole stack. Local workaround until {@code MainClone} takes the base branch.
 */
public final class BaseBranch {

    static final String DEFAULT = "master";

    private BaseBranch() {}

    /**
     * The tip of {@code baseRef}: {@code masterTip} for master, otherwise fetched with an explicit refspec into
     * {@code refs/remotes/origin/<baseRef>} of the main clone.
     */
    public static CommitSha pin(
            ProcessRunner runner,
            Path mainClone,
            Map<String, String> gitEnvironment,
            String baseRef,
            CommitSha masterTip) {
        if (baseRef.equals(DEFAULT)) {
            return masterTip;
        }
        if (!RecordingClone.isSafeBranchName(baseRef)) {
            throw new IllegalArgumentException("unsafe base branch name: " + baseRef);
        }
        String ref = "refs/remotes/origin/" + baseRef;
        ProcessResult fetch = git(
                runner,
                mainClone,
                gitEnvironment,
                Duration.ofMinutes(5),
                List.of("git", "fetch", "--no-tags", "origin", "+refs/heads/" + baseRef + ":" + ref));
        if (!fetch.succeeded()) {
            throw new InfrastructureException("cannot fetch base branch " + baseRef + ": " + fetch.stderrText());
        }
        ProcessResult tip = git(
                runner,
                mainClone,
                gitEnvironment,
                Duration.ofSeconds(10),
                List.of("git", "rev-parse", "--verify", "--end-of-options", ref + "^{commit}"));
        if (!tip.succeeded()) {
            throw new InfrastructureException("cannot resolve " + ref + ": " + tip.stderrText());
        }
        return CommitSha.of(tip.stdoutText().strip());
    }

    private static ProcessResult git(
            ProcessRunner runner, Path dir, Map<String, String> env, Duration timeout, List<String> command) {
        return runner.run(ProcessSpec.of(command)
                .in(dir)
                .env(env)
                .cleanEnvironment()
                .timeout(timeout)
                .build());
    }
}
