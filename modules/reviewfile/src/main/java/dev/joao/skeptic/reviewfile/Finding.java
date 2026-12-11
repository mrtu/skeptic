package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A typed finding extracted from the Findings section.
 *
 * @param id the finding ID
 * @param severity the current severity: the {@code Severity} line a pass wrote, else the newest log row that
 *     records a change, else the id letter, which never changes
 * @param title the finding title
 * @param where the Where field content (path:line, range, or bare basename)
 * @param raised the date the finding was raised
 * @param status the status (Open, Regressed, etc.)
 * @param what the What field content
 * @param failure the Failure field content (optional for Nitpicks)
 * @param rule the Rule field content
 * @param block the finding's block as the file has it, from its heading to its last line, without the blank lines and
 *     text written after it: Markdown, code fences and continuation lines as they are (FIX-34, THR review T2-2). Empty
 *     for a finding not read from a file
 */
public record Finding(
        FindingFileId id,
        Severity severity,
        String title,
        Optional<String> where,
        Optional<LocalDate> raised,
        Optional<String> status,
        Optional<String> what,
        Optional<String> failure,
        Optional<String> rule,
        Optional<String> block) {

    /** A finding with no block text: one not read from a file. */
    public Finding(
            FindingFileId id,
            Severity severity,
            String title,
            Optional<String> where,
            Optional<LocalDate> raised,
            Optional<String> status,
            Optional<String> what,
            Optional<String> failure,
            Optional<String> rule) {
        this(id, severity, title, where, raised, status, what, failure, rule, Optional.empty());
    }
}
