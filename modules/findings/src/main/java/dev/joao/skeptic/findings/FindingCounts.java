package dev.joao.skeptic.findings;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import java.util.Map;
import java.util.Set;

/**
 * Counts of the store's findings, read in one grouped query for every PR, for the queue (wave UXb review, U7-6): a
 * count never loads a finding's anchors or flow.
 */
public interface FindingCounts {

    /**
     * The findings in one of {@code statuses}, per PR and current severity. A PR with none is left out, and so is a
     * severity with none.
     */
    Map<PrNumber, Map<Severity, Integer>> byPrAndSeverity(Set<FindingStatus> statuses);
}
