package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Fetches the previous review's head into the main clone, on its own (wave 3 review F2-1). The SHA comes from the
 * review file, which the agent wrote, or from an older snapshot, and GitHub may no longer serve it: a force-push and
 * garbage collection, or a wrong SHA. In the one fetch of {@code MainClone} it would fail every sync of the PR, so
 * here a failure is only reported, and {@code rebase_check.sh} then says the commit is unreachable.
 */
public final class PreviousHead {

    private static final System.Logger LOG = System.getLogger(PreviousHead.class.getName());

    private PreviousHead() {}

    /** Fetches {@code sha} into {@code refs/heads/previous-<pr>}. False, never an exception, when it can't. */
    public static boolean fetch(
            ProcessRunner runner, Path mainClone, Map<String, String> gitEnvironment, PrNumber pr, CommitSha sha) {
        try {
            ProcessResult result = runner.run(ProcessSpec.of(List.of(
                            "git",
                            "fetch",
                            "--no-tags",
                            "origin",
                            "+" + sha.hex() + ":refs/heads/previous-" + pr.value()))
                    .in(mainClone)
                    .env(gitEnvironment)
                    .cleanEnvironment()
                    .timeout(Duration.ofMinutes(5))
                    .build());
            if (result.succeeded()) {
                return true;
            }
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Cannot fetch the previous head " + sha.hex() + " of PR " + pr.value()
                            + ", the re-review goes on without it: "
                            + result.stderrText().strip());
            return false;
        } catch (RuntimeException e) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Cannot fetch the previous head " + sha.hex() + " of PR " + pr.value(),
                    e);
            return false;
        }
    }
}
