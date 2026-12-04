package dev.joao.skeptic.findings;

import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import java.util.List;
import java.util.Optional;

/**
 * Merges findings from the review file and agent submissions (DESIGN §7.7 step 5). The file text wins
 * on conflicts, anchors and flow come from submissions where available, and mismatches are flagged.
 */
public interface FindingMerger {
    /**
     * Merge findings from the parsed review file and submissions from one job, then persist with
     * stable surrogate keys.
     *
     * @param pr the PR number
     * @param file parsed review file (or empty if this is a first review)
     * @param submissions findings submitted by the agent during the job
     * @return merged findings with stable surrogate keys keyed by (pr, fileId)
     */
    List<MergedFinding> mergeAndPersist(PrNumber pr, ReviewFileView file, List<FindingSubmission> submissions);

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
