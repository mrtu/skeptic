package dev.joao.skeptic.workflows.since;

import dev.joao.skeptic.ai.rundir.RunSpec;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.review.RebaseRecord;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * What changed between the previous review's head and a newer head of the same PR (UX §3.4, contract
 * {@code SinceLastReview}), measured by Skeptic from git. Built by {@link SinceLastReviews}. Every list is in a
 * deterministic order.
 *
 * @param from the previous review's head ({@code Reviewed at head} of its file)
 * @param fromBase the previous review's base ({@code Base SHA} of its file), when it names one
 * @param to the newer head
 * @param toBase the newer head's merge-base
 * @param rebase the verdict sync recorded for {@code to} against {@code from}, if any
 * @param commits the commits of {@code to} that are in neither {@code from} nor {@code toBase}, oldest first, at most
 *     {@link #COMMIT_LIMIT}: the newest ones when there are more
 * @param commitsListed whether {@code commits} is every commit, the newest at the limit, or nothing git could read
 * @param files the files changed between {@code from} and {@code to}, by path, at most {@link #FILE_LIMIT}
 * @param filesListed whether {@code files} is every file, the first at the limit, or nothing git could read
 * @param findings each finding of the previous review (one with a file id), by file id, with its anchor state at
 *     {@code to}
 */
public record SinceLastReview(
        CommitSha from,
        Optional<CommitSha> fromBase,
        CommitSha to,
        CommitSha toBase,
        Optional<RebaseRecord> rebase,
        List<Commit> commits,
        Listed commitsListed,
        List<ChangedFile> files,
        Listed filesListed,
        List<PriorFinding> findings) {

    /** The most commits listed. */
    public static final int COMMIT_LIMIT = 50;

    /** The most files listed. */
    public static final int FILE_LIMIT = 200;

    /** The longest commit subject or author kept, in characters (contract {@code maxLength}). */
    public static final int TEXT_LIMIT = 200;

    public SinceLastReview {
        commits = List.copyOf(commits);
        files = List.copyOf(files);
        findings = List.copyOf(findings);
        if (commits.size() > COMMIT_LIMIT || files.size() > FILE_LIMIT) {
            throw new IllegalArgumentException(
                    "over the limits: " + commits.size() + " commits, " + files.size() + " files");
        }
        if ((commitsListed == Listed.UNREAD && !commits.isEmpty())
                || (filesListed == Listed.UNREAD && !files.isEmpty())) {
            throw new IllegalArgumentException("a list git could not read is empty");
        }
    }

    /** How much of a list was read (UX2-3): "cut at the limit" and "git could not read it" are different facts. */
    public enum Listed {
        /** Every item. */
        COMPLETE,
        /** The items up to the limit, and there are more. */
        CUT,
        /** Nothing: git could not read the list (an unknown commit, a timeout, output over the cap). */
        UNREAD
    }

    /** True when commits or files were cut at their limits, or could not be read (contract {@code truncated}). */
    public boolean truncated() {
        return commitsListed != Listed.COMPLETE || filesListed != Listed.COMPLETE;
    }

    /** True when git could not read the commits or the files. */
    public boolean unread() {
        return commitsListed == Listed.UNREAD || filesListed == Listed.UNREAD;
    }

    /**
     * A commit since the previous review.
     *
     * @param subject the first line of its message, untrusted, at most {@link #TEXT_LIMIT} characters with no control
     *     characters
     * @param author its author's name, untrusted, as {@code subject}
     */
    public record Commit(CommitSha sha, String subject, String author, Instant committedAt) {}

    /**
     * A file changed since the previous review, by path.
     *
     * @param additions lines added, or for a rebased PR the lines its change gained
     * @param deletions lines removed, or for a rebased PR the lines its change lost
     */
    public record ChangedFile(RepoPath path, ChangeType change, int additions, int deletions) {}

    /**
     * A finding of the previous review.
     *
     * @param title untrusted text from the review file or the agent
     * @param anchorState where its primary anchor stands at {@code to}
     */
    public record PriorFinding(
            FindingKey key,
            Optional<FindingFileId> fileId,
            Severity severity,
            String title,
            FindingStatus status,
            AnchorState anchorState) {}

    /** Where a finding's primary anchor stands at the newer head (contract {@code AnchorState}). */
    public enum AnchorState {
        /** The same lines with the same text. */
        UNCHANGED,
        /** The file is there, but the anchored lines changed. */
        CODE_CHANGED,
        /** The same text at other lines, or under a renamed path. */
        MOVED,
        /** The file is gone, or git could not read it. */
        LOST,
        /** The finding has no anchor. */
        NO_ANCHOR
    }

    /**
     * The same facts as the addendum's "Since the last review" section takes them, with each list's completeness: a
     * list git could not read is said to be not read there, never "None." or "there are more" (UX2-3, FIX-27).
     */
    public RunSpec.Since toRunSpec() {
        return new RunSpec.Since(
                from,
                fromBase,
                to,
                toBase,
                rebase.map(RebaseRecord::result),
                commits.stream()
                        .map(c -> new RunSpec.Commit(c.sha(), c.author(), c.subject()))
                        .toList(),
                files.stream()
                        .map(f -> new RunSpec.File(f.path(), f.change(), f.additions(), f.deletions()))
                        .toList(),
                listed(commitsListed),
                listed(filesListed),
                findings.stream()
                        .map(f -> new RunSpec.Finding(
                                f.fileId(),
                                f.severity(),
                                f.title(),
                                f.status(),
                                f.anchorState().name()))
                        .toList());
    }

    private static RunSpec.Listed listed(Listed listed) {
        return switch (listed) {
            case COMPLETE -> RunSpec.Listed.COMPLETE;
            case CUT -> RunSpec.Listed.CUT;
            case UNREAD -> RunSpec.Listed.UNREAD;
        };
    }
}
