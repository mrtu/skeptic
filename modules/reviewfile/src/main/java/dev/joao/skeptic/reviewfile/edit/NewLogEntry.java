package dev.joao.skeptic.reviewfile.edit;

import dev.joao.skeptic.core.model.CommitSha;
import java.time.LocalDate;
import java.util.List;

/**
 * A Review log entry to append. It is written newest first, as
 * {@code ### <date> - <kind> @ `<sha>` (skill <version>) - <verdict>}, then the opening paragraph, then a
 * disposition table with one row per finding id.
 *
 * @param date the date of the pass, not before the current newest entry (R021)
 * @param kind the entry kind
 * @param head the head commit the pass looked at, written abbreviated to ten characters
 * @param skillVersion the skill version of the pass
 * @param verdict the verdict of the pass
 * @param opening what moved since the last pass, one or more lines of prose
 * @param rows exactly one row per finding id in the file (R022)
 */
public record NewLogEntry(
        LocalDate date,
        LogEntryKind kind,
        CommitSha head,
        LocalDate skillVersion,
        Verdict verdict,
        String opening,
        List<LogRow> rows) {
    public NewLogEntry {
        rows = List.copyOf(rows);
    }
}
