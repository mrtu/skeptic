package dev.joao.skeptic.workflows.since;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.workflows.internal.since.GitCommitLog;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The commits between two heads. {@code GitObjects.log} reads one path's history from one commit, so this port reads
 * a range: {@code git log <to> ^<excluded>...} in the main clone.
 */
@FunctionalInterface
public interface CommitLog {

    /**
     * The commits reachable from {@code to} and from none of {@code excluded}, newest first, at most {@code limit}.
     * Subjects and authors are cut at {@link SinceLastReview#TEXT_LIMIT} characters, control characters removed.
     *
     * @return empty when git could not list them
     */
    Optional<Listing> between(CommitSha to, List<CommitSha> excluded, int limit);

    /**
     * What a log listed.
     *
     * @param commits newest first
     * @param more true when there were more than the limit
     */
    record Listing(List<SinceLastReview.Commit> commits, boolean more) {
        public Listing {
            commits = List.copyOf(commits);
        }
    }

    /**
     * The log of the clone at {@code clone}: {@code git log} with an argument array, a clean environment without the
     * caller's {@code GIT_*} variables, a timeout and bounded output.
     */
    static CommitLog git(ProcessRunner runner, Path clone, Map<String, String> environment) {
        return new GitCommitLog(runner, clone, environment);
    }
}
