package dev.joao.skeptic.reviewfile;

import java.time.LocalDate;
import java.util.List;

/**
 * A typed log entry from the Review log section.
 *
 * @param date the review date
 * @param kind the entry kind (initial review, re-review, human pass, or unknown)
 * @param sha the commit SHA reviewed (as it appears, 6-40 hex digits)
 * @param skillVersion the skill version date
 * @param verdict the verdict for this review pass
 * @param dispositions the disposition rows for this entry
 */
public record LogEntry(
        LocalDate date,
        String kind,
        String sha,
        LocalDate skillVersion,
        String verdict,
        List<DispositionRow> dispositions) {
    public LogEntry {
        dispositions = List.copyOf(dispositions);
    }
}
