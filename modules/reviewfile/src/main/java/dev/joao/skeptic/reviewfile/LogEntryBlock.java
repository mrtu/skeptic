package dev.joao.skeptic.reviewfile;

import java.time.LocalDate;

/**
 * A log entry block within the Review log section, documenting one review or re-review pass.
 *
 * <p>The format is {@code ### <date> - <kind> @ `<sha>` (skill <version>) - <verdict>}, followed
 * by an opening paragraph and a disposition table.
 *
 * @param rawText the complete log entry including the heading, opening paragraph and disposition table
 * @param date    the review date
 * @param kind    the entry kind, either {@code initial review} or {@code re-review}
 * @param sha     the commit SHA reviewed, as it appears in the entry (may be 6-40 hex digits)
 * @param skill   the skill version date in ISO format
 * @param verdict the verdict word such as {@code Approve}, {@code Request Changes} or {@code Needs Discussion}
 */
public record LogEntryBlock(String rawText, LocalDate date, String kind, String sha, LocalDate skill, String verdict)
        implements Block {
    public LogEntryBlock {
        if (rawText == null || date == null || kind == null || sha == null || skill == null || verdict == null) {
            throw new IllegalArgumentException("all fields must be non-null");
        }
    }
}
