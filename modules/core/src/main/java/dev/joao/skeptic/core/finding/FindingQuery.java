package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads findings for a PR.
 *
 * <p>Implementation: {@code findings}. Fake: {@code InMemoryFindings}. Contract: {@code SubmissionSinkContract}.
 */
public interface FindingQuery {
    /** Findings of a PR ordered by severity, then file id, then creation. */
    List<FindingView> findings(PrNumber pr);

    Optional<FindingView> finding(FindingKey key);

    /**
     * The findings a job submitted through {@code submit_finding}, in the order of first submission. A resubmitted id
     * keeps its position and its latest form. Reconcile merges the review file with exactly these (DESIGN §7.7).
     */
    List<FindingSubmission> submissions(JobId job);

    /**
     * Pending user decisions for a PR: OPEN findings from the latest review whose disposition the
     * user hasn't decided yet (no human disposition recorded). Returns a map from finding file id
     * to the finding view.
     */
    Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr);

    /**
     * Dispositions from the most recent review for a PR whose review file was merged. Returns a map from finding file
     * id to its disposition. A disposition of a job that promoted nothing (cancelled, needs attention) never counts
     * (F9-4).
     */
    Map<FindingFileId, Disposition> latestDispositions(PrNumber pr);
}
