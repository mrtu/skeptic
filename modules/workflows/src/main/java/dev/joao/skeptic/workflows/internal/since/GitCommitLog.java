package dev.joao.skeptic.workflows.internal.since;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.workflows.internal.sync.ScriptEnvironment;
import dev.joao.skeptic.workflows.since.CommitLog;
import dev.joao.skeptic.workflows.since.SinceLastReview;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code git log --max-count=<limit + 1> <to> ^<excluded>... --} in a clone. Every argument is a full SHA Skeptic
 * pinned or a fixed option, so nothing from the PR reaches the command line. Fields are NUL-separated, so a subject
 * can't forge one, and the output is capped: a log that would exceed it counts as not read.
 */
public final class GitCommitLog implements CommitLog {

    /** The most bytes read from git: 51 lines of a few kilobytes each, with room for long subjects. */
    static final long MAX_OUTPUT = 4L * 1024 * 1024;

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final System.Logger log = System.getLogger(GitCommitLog.class.getName());

    private final ProcessRunner runner;
    private final Path clone;
    private final Map<String, String> environment;

    public GitCommitLog(ProcessRunner runner, Path clone, Map<String, String> inherited) {
        this.runner = runner;
        this.clone = clone;
        this.environment = ScriptEnvironment.forGit(inherited);
    }

    @Override
    public Optional<Listing> between(CommitSha to, List<CommitSha> excluded, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1: " + limit);
        }
        List<String> command = new ArrayList<>(List.of(
                "git",
                "log",
                "--no-color",
                "--no-show-signature",
                "--max-count=" + (limit + 1),
                "--format=%H%x00%an%x00%ct%x00%s",
                to.hex()));
        excluded.stream().filter(e -> !e.equals(to)).forEach(e -> command.add("^" + e.hex()));
        command.add("--");
        ProcessResult result = runner.run(ProcessSpec.of(command)
                .in(clone)
                .env(environment)
                .cleanEnvironment()
                .timeout(TIMEOUT)
                .maxOutputBytes(MAX_OUTPUT)
                .build());
        if (!result.succeeded()) {
            log.log(
                    System.Logger.Level.WARNING,
                    "git log of " + to.hex() + " failed (exit " + result.exitCode() + ", timed out " + result.timedOut()
                            + ", truncated " + result.truncated() + ")");
            return Optional.empty();
        }
        List<SinceLastReview.Commit> commits = new ArrayList<>();
        for (String line : result.stdoutText().split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            String[] fields = line.split("\0", 4);
            if (fields.length < 4) {
                log.log(System.Logger.Level.WARNING, "git log printed a line without four fields");
                return Optional.empty();
            }
            try {
                commits.add(new SinceLastReview.Commit(
                        CommitSha.of(fields[0]),
                        UntrustedText.line(fields[3], SinceLastReview.TEXT_LIMIT),
                        UntrustedText.line(fields[1], SinceLastReview.TEXT_LIMIT),
                        Instant.ofEpochSecond(Long.parseLong(fields[2]))));
            } catch (IllegalArgumentException e) {
                log.log(System.Logger.Level.WARNING, "git log printed a line that does not parse", e);
                return Optional.empty();
            }
        }
        boolean more = commits.size() > limit;
        return Optional.of(new Listing(more ? commits.subList(0, limit) : commits, more));
    }
}
