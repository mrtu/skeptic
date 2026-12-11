package dev.joao.skeptic.findings;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.util.List;
import java.util.Optional;

/**
 * Merges findings from the review file and agent submissions (DESIGN §7.7 step 5). The file text wins
 * on conflicts, anchors and flow come from submissions where available, and mismatches are flagged.
 *
 * <p>The merge is the only place a submission reaches a finding a review already merged (F5-1): the sink only records
 * it. So the merge runs after the review file is promoted, never before.
 */
public interface FindingMerger {
    /**
     * Merges the parsed review file with the findings {@code job} submitted ({@code FindingQuery.submissions(job)}),
     * then persists them with stable surrogate keys, in one transaction. Each submitted finding gets the
     * submission's anchors and flow, checked at the commits the sink recorded.
     *
     * @param pr the PR number
     * @param file parsed review file (or empty if this is a first review)
     * @param job the review job whose submissions are merged. A job that submitted nothing merges the file alone
     * @return merged findings with stable surrogate keys keyed by (pr, fileId)
     */
    List<MergedFinding> mergeAndPersist(PrNumber pr, ReviewFileView file, JobId job);

    /**
     * {@link #mergeAndPersist(PrNumber, ReviewFileView, JobId)}, recorded in each changed finding's history as made by
     * {@code actor}: the review job for a review and its re-merge, the carry job for a carry forward. {@code operation}
     * is what the history calls the merge: {@code MERGED} for a review, {@code CARRIED_FORWARD} for a carry,
     * {@code FILE_RESTORED} for a whole-file restore (THR-8). A finding the merge creates is {@code CREATED}, one whose
     * primary anchor alone moved or was lost {@code REANCHORED}. The three-argument form records {@code SYSTEM} and
     * {@code MERGED}.
     *
     * <p>A merger that keeps no history (a test's) ignores the actor and operation.
     */
    default List<MergedFinding> mergeAndPersist(
            PrNumber pr, ReviewFileView file, JobId job, Actor actor, EventOperation operation) {
        return mergeAndPersist(pr, file, job);
    }

    record MergedFinding(
            FindingKey key,
            FindingFileId fileId,
            String title,
            dev.joao.skeptic.core.model.Severity severity,
            Optional<dev.joao.skeptic.core.model.Introduced> introduced,
            MergeOrigin origin,
            List<dev.joao.skeptic.core.finding.AnchorInput> anchors,
            FlowStatus flowStatus,
            List<dev.joao.skeptic.core.finding.FlowStep> flow,
            List<MismatchFlag> mismatches) {
        public MergedFinding {
            anchors = List.copyOf(anchors);
            flow = List.copyOf(flow);
            mismatches = List.copyOf(mismatches);
        }
    }

    enum MergeOrigin {
        /** In both file and submission. */
        BOTH,
        /** In file only, no submission. */
        FILE_ONLY,
        /** Submitted but not in file. */
        NOT_IN_FILE
    }

    enum FlowStatus {
        /** Flow from submission. */
        SUBMITTED,
        /** Flow absent (file-only finding). */
        ABSENT,
        /** Flow computed from enclosing symbol (future). */
        COMPUTED
    }

    enum MismatchFlag {
        SEVERITY,
        TITLE,
        PRIMARY_ANCHOR_OUTSIDE_WHERE
    }
}
