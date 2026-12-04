package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A typed finding extracted from the Findings section.
 *
 * @param id the finding ID
 * @param severity the severity (from the section heading or the ID letter)
 * @param title the finding title
 * @param where the Where field content (path:line, range, or bare basename)
 * @param raised the date the finding was raised
 * @param status the status (Open, Regressed, etc.)
 * @param what the What field content
 * @param failure the Failure field content (optional for Nitpicks)
 * @param rule the Rule field content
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
        Optional<String> rule) {}
