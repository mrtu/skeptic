package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** The status a review file gives a finding, as the merge and the export read it (wave M2b review, X-1). */
public final class FileStatuses {
    // "Open (reduced)", "Regressed - the bound was removed": the lint reads the first word
    private static final Pattern DISPOSITION_WORD = Pattern.compile("[(\\[;–—]|\\s-\\s");

    private FileStatuses() {}

    /** A finding in the Findings section: Open or Regressed, qualifiers dropped as the lint does. */
    public static Disposition inFindings(Finding finding) {
        String word = finding.status()
                .map(s -> DISPOSITION_WORD.split(s.replace("*", "").replace("`", ""), 2)[0].strip())
                .orElse("Open");
        return Disposition.fromLabel(word).filter(Disposition::keepsFindingOpen).orElse(Disposition.OPEN);
    }

    /** The newest disposition the log gives the id, for an id no longer in the Findings section. */
    public static Optional<Disposition> latest(List<LogEntry> newestFirst, FindingFileId id) {
        for (LogEntry entry : newestFirst) {
            for (DispositionRow row : entry.dispositions()) {
                if (row.id().equals(id)) {
                    return Optional.of(row.disposition());
                }
            }
        }
        return Optional.empty();
    }

    public static FindingStatus status(Disposition disposition) {
        return switch (disposition) {
            case OPEN -> FindingStatus.OPEN;
            case FIXED -> FindingStatus.FIXED;
            case NOT_RELEVANT -> FindingStatus.NOT_RELEVANT;
            case VOIDED -> FindingStatus.VOIDED;
            case REGRESSED -> FindingStatus.REGRESSED;
        };
    }
}
