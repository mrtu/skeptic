package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * What review jobs recorded: their outcome, each {@code claude} call, permission denials and canary hits (for
 * {@code /api/jobs/{id}/canary}), and the findings submitted through MCP.
 */
public interface ReviewRuns {

    /**
     * The SQLite store in {@code skeptic.db} (tables of {@code V003__review.sql} and {@code V006}). Submissions are
     * read from the findings store, which records them by job.
     */
    static ReviewRuns sqlite(DataSource dataSource, FindingQuery findings) {
        return new ReviewRunRepository(dataSource, findings);
    }

    Optional<ReviewRun> find(JobId job);

    /**
     * The PR's newest review run, by job id (a ULID, so in the order the jobs were made), for {@link ResumableReviews}. The SQLite store reads it, and an
     * implementation that keeps no runs by PR has none.
     */
    default Optional<ReviewRun> latest(PrNumber pr) {
        return Optional.empty();
    }

    /** The job's {@code claude} calls in order: the review, then a repair or a resume. */
    List<Call> calls(JobId job);

    List<Denial> denials(JobId job);

    List<CanaryHit> canaryHits(JobId job);

    /**
     * Findings the agent submitted during the job, in submission order. A resubmitted id keeps its latest form. The
     * findings store's {@link FindingQuery#submissions}.
     */
    List<FindingSubmission> submissions(JobId job);

    /**
     * One review job.
     *
     * @param reviewName the review file's name when one existed at job start
     * @param previousSha256 SHA-256 of {@code previous.md}, empty when there was no review file
     * @param model the model the run used, empty on runs recorded before FIX-6
     * @param effort the effort the run used, empty on runs recorded before FIX-6
     * @param sessionId the claude session, stored as soon as {@code system/init} reports it
     * @param costUsd the sum of the job's call costs
     * @param lintOutput the last lint output
     * @param conflictDiff the three-way diff of a promotion conflict
     */
    record ReviewRun(
            JobId job,
            PrNumber pr,
            CommitSha head,
            CommitSha mergeBase,
            Path runDirectory,
            Optional<String> skillSha256,
            Optional<String> reviewName,
            Optional<String> previousSha256,
            Optional<String> model,
            Optional<String> effort,
            Optional<String> sessionId,
            double sessionCostUsd,
            double costUsd,
            JobStatus status,
            Optional<String> reasonCode,
            Optional<String> reason,
            Optional<String> lintOutput,
            Optional<String> conflictDiff,
            Optional<Path> promotedPath,
            Optional<String> promotedSha256,
            Instant startedAt,
            Optional<Instant> finishedAt) {

        /** A run recorded before the model and effort were (FIX-6): both empty. */
        public ReviewRun(
                JobId job,
                PrNumber pr,
                CommitSha head,
                CommitSha mergeBase,
                Path runDirectory,
                Optional<String> skillSha256,
                Optional<String> reviewName,
                Optional<String> previousSha256,
                Optional<String> sessionId,
                double sessionCostUsd,
                double costUsd,
                JobStatus status,
                Optional<String> reasonCode,
                Optional<String> reason,
                Optional<String> lintOutput,
                Optional<String> conflictDiff,
                Optional<Path> promotedPath,
                Optional<String> promotedSha256,
                Instant startedAt,
                Optional<Instant> finishedAt) {
            this(
                    job,
                    pr,
                    head,
                    mergeBase,
                    runDirectory,
                    skillSha256,
                    reviewName,
                    previousSha256,
                    Optional.empty(),
                    Optional.empty(),
                    sessionId,
                    sessionCostUsd,
                    costUsd,
                    status,
                    reasonCode,
                    reason,
                    lintOutput,
                    conflictDiff,
                    promotedPath,
                    promotedSha256,
                    startedAt,
                    finishedAt);
        }
    }

    /** One {@code claude} call: {@code review}, {@code repair} or {@code resume}. */
    record Call(
            int seq,
            String kind,
            String status,
            Optional<String> reasonCode,
            Optional<String> reason,
            Optional<String> sessionId,
            double costUsd,
            int turns,
            int tokensIn,
            int tokensOut,
            Optional<Integer> exitCode,
            String assertionFailuresJson) {}

    /** A permission denial from a call's {@code result} event. Write and network denials are flagged. */
    record Denial(
            int callSeq,
            String toolName,
            String toolUseId,
            String toolInputJson,
            RunOutcome.Denial.Category category,
            boolean flagged) {}

    /** A connection to a call's canary port. */
    record CanaryHit(int callSeq, Instant at, RunOutcome.CanaryHit.Phase phase, boolean fatal) {}
}
