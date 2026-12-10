package dev.joao.skeptic.workflows.internal.since;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.workflows.internal.sync.ScriptEnvironment;
import dev.joao.skeptic.workflows.since.CommitLog;
import dev.joao.skeptic.workflows.since.SinceLastReview;
import dev.joao.skeptic.workflows.text.UntrustedText;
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

    /**
     * The widest author and subject git prints, in columns, cut by git itself (UX2-3): a first paragraph of megabytes,
     * which the PR's author controls, must not push the log over {@link #MAX_OUTPUT} and blank the list. Wider than
     * {@link SinceLastReview#TEXT_LIMIT}, so the cut that shows is ours. Shorter values are padded with spaces, which
     * the cleaning strips.
     */
    static final int GIT_COLUMNS = 1_000;

    private static final String BOUNDED = "%<(" + GIT_COLUMNS + ",trunc)";

    /**
     * The most bytes read for one commit when the whole log was over {@link #MAX_OUTPUT}: room for {@link #GIT_COLUMNS}
     * columns of four-byte characters in both the author and the subject.
     */
    static final long RECORD_MAX = 16L * GIT_COLUMNS;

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
                "--format=%H%x00" + BOUNDED + "%an%x00%ct%x00" + BOUNDED + "%s",
                to.hex()));
        // An excluded commit equal to to stays: "to ^to" is no commit, which is what a review at the same head has
        // seen since (UX2-2)
        excluded.forEach(e -> command.add("^" + e.hex()));
        command.add("--");
        ProcessResult result = run(command, MAX_OUTPUT);
        if (result.truncated() && !result.timedOut()) {
            // A record git could not cut by columns (a subject of combining marks has none): read again one commit at
            // a time, each bounded in bytes, so one commit never blanks the list (wave UXb review, F24-2)
            return oneByOne(to, excluded, limit);
        }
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
        return Optional.of(listing(commits, limit));
    }

    private static Listing listing(List<SinceLastReview.Commit> commits, int limit) {
        boolean more = commits.size() > limit;
        return new Listing(more ? commits.subList(0, limit) : commits, more);
    }

    private ProcessResult run(List<String> command, long maxOutput) {
        return runner.run(ProcessSpec.of(command)
                .in(clone)
                .env(environment)
                .cleanEnvironment()
                .timeout(TIMEOUT)
                .maxOutputBytes(maxOutput)
                .build());
    }

    /**
     * The commits listed by sha first ({@code git rev-list}, 41 bytes each), then each one's fields read on their own
     * and cut at {@link #RECORD_MAX} bytes: what a cut leaves of the author or the subject is shown, cleaned and cut
     * again to {@link SinceLastReview#TEXT_LIMIT}.
     */
    private Optional<Listing> oneByOne(CommitSha to, List<CommitSha> excluded, int limit) {
        List<String> revList = new ArrayList<>(List.of("git", "rev-list", "--max-count=" + (limit + 1), to.hex()));
        excluded.forEach(e -> revList.add("^" + e.hex()));
        revList.add("--");
        ProcessResult listed = run(revList, (limit + 1L) * 41 + 1);
        if (!listed.succeeded()) {
            log.log(
                    System.Logger.Level.WARNING,
                    "git rev-list of " + to.hex() + " failed (exit " + listed.exitCode() + ")");
            return Optional.empty();
        }
        List<SinceLastReview.Commit> commits = new ArrayList<>();
        for (String line : listed.stdoutText().split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            Optional<SinceLastReview.Commit> commit;
            try {
                commit = one(CommitSha.of(line.strip()));
            } catch (IllegalArgumentException e) {
                log.log(System.Logger.Level.WARNING, "git rev-list printed a line that is not a sha", e);
                return Optional.empty();
            }
            if (commit.isEmpty()) {
                return Optional.empty();
            }
            commits.add(commit.get());
        }
        return Optional.of(listing(commits, limit));
    }

    /** One commit's time, author and subject, in that order, so a cut takes the subject first. */
    private Optional<SinceLastReview.Commit> one(CommitSha sha) {
        ProcessResult result = run(
                List.of(
                        "git",
                        "log",
                        "--no-color",
                        "--no-show-signature",
                        "--max-count=1",
                        "--format=%ct%x00" + BOUNDED + "%an%x00" + BOUNDED + "%s",
                        sha.hex(),
                        "--"),
                RECORD_MAX);
        if ((result.exitCode() != 0 && !result.truncated()) || result.timedOut()) {
            log.log(
                    System.Logger.Level.WARNING,
                    "git log of " + sha.hex() + " failed (exit " + result.exitCode() + ")");
            return Optional.empty();
        }
        String[] fields = result.stdoutText().split("\0", 3);
        try {
            return Optional.of(new SinceLastReview.Commit(
                    sha,
                    UntrustedText.line(fields.length > 2 ? fields[2] : "", SinceLastReview.TEXT_LIMIT),
                    UntrustedText.line(fields.length > 1 ? fields[1] : "", SinceLastReview.TEXT_LIMIT),
                    Instant.ofEpochSecond(Long.parseLong(fields[0].strip()))));
        } catch (NumberFormatException e) {
            log.log(System.Logger.Level.WARNING, "git log printed no commit time for " + sha.hex(), e);
            return Optional.empty();
        }
    }
}
