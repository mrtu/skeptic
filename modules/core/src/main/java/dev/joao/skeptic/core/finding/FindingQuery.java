package dev.joao.skeptic.core.finding;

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
     * Pending user decisions for a PR: OPEN findings from the latest review whose disposition the
     * user hasn't decided yet (no human disposition recorded). Returns a map from finding file id
     * to the finding view.
     */
    Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr);

    /**
     * Dispositions from the most recent review for a PR. Returns a map from finding file id to its
     * disposition.
     */
    Map<FindingFileId, Disposition> latestDispositions(PrNumber pr);
}
