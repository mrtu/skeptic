package dev.joao.skeptic.reviewfile.edit;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import java.util.Optional;

/**
 * One row of a new log entry's disposition table.
 *
 * <p>A row with a {@code newSeverity} records a severity change: the finding keeps its id and its section
 * (R014, R041), the row's rationale says what changed, and the finding block gets a {@code Severity} line
 * with the current severity. A severity change is only possible as a log row, so it is never applied
 * without being recorded (DESIGN §7.8, {@code SKILL.md} "Finding IDs are permanent").
 *
 * @param id the finding id
 * @param disposition the disposition for this pass
 * @param rationale the one-line rationale, never blank (R025)
 * @param newSeverity the finding's new severity, if this pass changes it
 */
public record LogRow(FindingFileId id, Disposition disposition, String rationale, Optional<Severity> newSeverity) {

    /** A row that leaves the finding's severity unchanged. */
    public static LogRow of(FindingFileId id, Disposition disposition, String rationale) {
        return new LogRow(id, disposition, rationale, Optional.empty());
    }

    /** A row that records a severity change. The disposition must keep the finding open. */
    public static LogRow severityChange(FindingFileId id, Disposition disposition, Severity to, String rationale) {
        return new LogRow(id, disposition, rationale, Optional.of(to));
    }
}
