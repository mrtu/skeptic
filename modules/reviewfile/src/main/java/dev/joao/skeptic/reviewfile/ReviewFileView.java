package dev.joao.skeptic.reviewfile;

import java.util.List;
import java.util.Optional;

/**
 * Typed view over a parsed review file, providing structured access to metadata, findings and log
 * entries.
 *
 * <p>This view is built from the raw blocks by parsing structured fields. Unknown or malformed
 * values produce parse problems rather than crashes.
 *
 * @param metadata the metadata extracted from the metadata table
 * @param findings the findings from the Findings section
 * @param logEntries the log entries from the Review log section, newest first
 * @param verdict the verdict from the Verdict section
 * @param problems any problems encountered while building the typed view
 */
public record ReviewFileView(
        Optional<Metadata> metadata,
        List<Finding> findings,
        List<LogEntry> logEntries,
        Optional<String> verdict,
        List<ParseProblem> problems) {
    public ReviewFileView {
        findings = List.copyOf(findings);
        logEntries = List.copyOf(logEntries);
        problems = List.copyOf(problems);
    }
}
