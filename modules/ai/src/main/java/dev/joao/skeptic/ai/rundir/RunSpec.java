package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.review.RebaseResult;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Specification for building a run directory.
 *
 * @param pr the pull request number
 * @param head the pinned head commit
 * @param mergeBase the merge-base commit
 * @param runRoot the root directory for this run (absolute path under {@code
 *     ~/.skeptic/runs/<job-id>})
 * @param skillSourceDir the source directory for the code-review skill (absolute path)
 * @param mcpUrl the MCP server URL (e.g., {@code http://127.0.0.1:7779/mcp})
 * @param mcpToken the bearer token for MCP authentication
 * @param enabledFeatureKeys feature keys to enable (e.g., {@code core}, {@code navigation}, {@code
 *     impact}, {@code overlay})
 * @param factsSummary the facts summary text to include in the addendum
 * @param effort the effort level for the review (e.g., {@code xhigh})
 * @param userContext what the user who started the review wrote for it (UX §3.5), untrusted text the addendum
 *     quotes in its own section. Empty for none
 * @param sinceLastReview what changed since the previous review (UX §3.4), which the addendum lists after the facts.
 *     Empty on a first review
 */
public record RunSpec(
        PrNumber pr,
        CommitSha head,
        CommitSha mergeBase,
        Path runRoot,
        Path skillSourceDir,
        String mcpUrl,
        String mcpToken,
        Set<String> enabledFeatureKeys,
        String factsSummary,
        String effort,
        Optional<String> userContext,
        Optional<Since> sinceLastReview) {
    public RunSpec {
        if (!runRoot.isAbsolute()) {
            throw new IllegalArgumentException("runRoot must be absolute: " + runRoot);
        }
        if (!skillSourceDir.isAbsolute()) {
            throw new IllegalArgumentException("skillSourceDir must be absolute: " + skillSourceDir);
        }
    }

    /** A spec with no user context and nothing since a previous review. */
    public RunSpec(
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            Path runRoot,
            Path skillSourceDir,
            String mcpUrl,
            String mcpToken,
            Set<String> enabledFeatureKeys,
            String factsSummary,
            String effort) {
        this(
                pr,
                head,
                mergeBase,
                runRoot,
                skillSourceDir,
                mcpUrl,
                mcpToken,
                enabledFeatureKeys,
                factsSummary,
                effort,
                Optional.empty(),
                Optional.empty());
    }

    /**
     * What changed between the previous review's head and this run's head, measured by Skeptic from git (UX §3.4).
     * Commit subjects and authors, paths and finding titles are untrusted: the addendum quotes them as data.
     *
     * @param from the previous review's head
     * @param fromBase the previous review's base, when its file names one
     * @param to this run's head
     * @param toBase this run's merge-base
     * @param rebase what {@code rebase_check.sh} decided for {@code to} against {@code from} at sync, if recorded
     * @param commits the commits between them, oldest first
     * @param files the files changed between them, by path
     * @param commitsListed whether {@code commits} is every commit, the newest at Skeptic's limit, or nothing git could
     *     read
     * @param filesListed whether {@code files} is every file, the first at Skeptic's limit, or nothing git could read
     * @param findings each prior finding with its anchor state at {@code to}
     */
    public record Since(
            CommitSha from,
            Optional<CommitSha> fromBase,
            CommitSha to,
            CommitSha toBase,
            Optional<RebaseResult> rebase,
            List<Commit> commits,
            List<File> files,
            Listed commitsListed,
            Listed filesListed,
            List<Finding> findings) {
        public Since {
            commits = List.copyOf(commits);
            files = List.copyOf(files);
            findings = List.copyOf(findings);
            if ((commitsListed == Listed.UNREAD && !commits.isEmpty())
                    || (filesListed == Listed.UNREAD && !files.isEmpty())) {
                throw new IllegalArgumentException("a list git could not read is empty");
            }
        }

        /** Both lists read whole, or both cut at Skeptic's limits when {@code truncated}. */
        public Since(
                CommitSha from,
                Optional<CommitSha> fromBase,
                CommitSha to,
                CommitSha toBase,
                Optional<RebaseResult> rebase,
                List<Commit> commits,
                List<File> files,
                boolean truncated,
                List<Finding> findings) {
            this(
                    from,
                    fromBase,
                    to,
                    toBase,
                    rebase,
                    commits,
                    files,
                    truncated ? Listed.CUT : Listed.COMPLETE,
                    truncated ? Listed.CUT : Listed.COMPLETE,
                    findings);
        }

        /** True when a list was cut at Skeptic's limits or could not be read. */
        public boolean truncated() {
            return commitsListed != Listed.COMPLETE || filesListed != Listed.COMPLETE;
        }
    }

    /** How much of a list Skeptic read (wave UXa review, UX2-3): cut at a limit and not read are different facts. */
    public enum Listed {
        /** Every item. */
        COMPLETE,
        /** The items up to Skeptic's limit, and there are more. */
        CUT,
        /** Nothing: git could not read the list. */
        UNREAD
    }

    /** A commit since the previous review. {@code author} and {@code subject} are untrusted. */
    public record Commit(CommitSha sha, String author, String subject) {}

    /** A file changed since the previous review, with its added and removed line counts. */
    public record File(RepoPath path, ChangeType change, int additions, int deletions) {}

    /**
     * A finding of the previous review. {@code title} is untrusted.
     *
     * @param anchorState where its primary anchor stands at the new head, such as {@code UNCHANGED}
     */
    public record Finding(
            Optional<FindingFileId> fileId,
            Severity severity,
            String title,
            FindingStatus status,
            String anchorState) {}
}
