package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import java.util.List;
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
}
