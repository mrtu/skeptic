package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;

import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.reviewfile.ReviewFile;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Whole passes built from the operations, in the order an export applies them. Each operation that touches
 * the Findings section only lints once its log entry is written, so a pass is the smallest unit that can.
 */
final class Passes {

    private Passes() {}

    static NewFinding retryFinding(Severity severity) {
        return new NewFinding(
                severity,
                "Retry ignores the limiter",
                "`src/main/java/io/example/export/ExportRetry.java:33`",
                PASS_DATE,
                "Retries call the exporter directly.",
                Optional.of("A failing export retries five times and none of them are limited."),
                "Concurrency & Performance - one gate for every path");
    }

    /** A re-review where every finding stays Open. */
    static ReviewFile allOpen(ReviewFile file, LogEntryKind kind) {
        return ReviewFileEditor.appendLogEntry(file, entry(kind, rows(file))).orElseThrow();
    }

    /** The first log entry of a draft with no Review log. */
    static ReviewFile initialReview(ReviewFile draft) {
        NewLogEntry entry = new NewLogEntry(
                LocalDate.of(2026, 2, 4),
                LogEntryKind.INITIAL_REVIEW,
                NEW_HEAD,
                SKILL,
                Verdict.REQUEST_CHANGES,
                "First pass. Raised 202-W1.",
                rows(draft));
        return ReviewFileEditor.appendLogEntry(draft, entry).orElseThrow();
    }

    /** 201-S1 Fixed and 201-N1 Voided: both blocks leave Findings, and the Nitpicks heading with N1. */
    static ReviewFile closeTwo(ReviewFile file, LogEntryKind kind) {
        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-S1")).orElseThrow();
        edited = ReviewFileEditor.removeFinding(edited, id("201-N1")).orElseThrow();
        return ReviewFileEditor.appendLogEntry(
                        edited,
                        entry(
                                kind,
                                rows(
                                        edited,
                                        LogRow.of(
                                                id("201-S1"),
                                                Disposition.FIXED,
                                                "The limit moved to configuration in `ExportConfig.java:9`"),
                                        LogRow.of(
                                                id("201-N1"),
                                                Disposition.VOIDED,
                                                "The message is quoted from the vendor library, so the earlier finding was wrong"))))
                .orElseThrow();
    }

    /** A new Warning and a new Blocker, the Blocker in a section that did not exist. */
    static ReviewFile insertTwo(ReviewFile file, LogEntryKind kind) {
        ReviewFile edited = ReviewFileEditor.insertFinding(file, retryFinding(Severity.WARNING))
                .orElseThrow()
                .file();
        edited = ReviewFileEditor.insertFinding(edited, retryFinding(Severity.BLOCKER))
                .orElseThrow()
                .file();
        return ReviewFileEditor.appendLogEntry(edited, entry(kind, rows(edited)))
                .orElseThrow();
    }

    /** 201-W2 promoted to Blocker: it keeps its id and its place under Warnings. */
    static ReviewFile promote(ReviewFile file, LogEntryKind kind) {
        LogRow change = LogRow.severityChange(
                id("201-W2"), Disposition.OPEN, Severity.BLOCKER, "an NTP step stops every export");
        return ReviewFileEditor.appendLogEntry(file, entry(kind, rows(file, change)))
                .orElseThrow();
    }

    /** 201-W1 Regressed, with its Status line to match. */
    static ReviewFile regress(ReviewFile file, LogEntryKind kind) {
        ReviewFile edited = ReviewFileEditor.setStatus(file, id("201-W1"), Disposition.REGRESSED)
                .orElseThrow();
        LogRow row =
                LogRow.of(id("201-W1"), Disposition.REGRESSED, "The shared bucket is back at `ExportLimiter.java:41`");
        return ReviewFileEditor.appendLogEntry(edited, entry(kind, rows(edited, row)))
                .orElseThrow();
    }

    /** The metadata rows a pass on a new head updates. */
    static ReviewFile newHead(ReviewFile file) {
        ReviewFile edited = ReviewFileEditor.setReviewedAtHead(file, NEW_HEAD).orElseThrow();
        edited = ReviewFileEditor.setBaseSha(edited, NEW_BASE).orElseThrow();
        return ReviewFileEditor.setMetadataRow(edited, "Review performed", PASS_DATE.toString())
                .orElseThrow();
    }

    /** Everything an export does at once: the human pass of DESIGN §7.8. */
    static ReviewFile export(ReviewFile file, LogEntryKind kind) {
        ReviewFile edited = ReviewFileEditor.removeFinding(file, id("201-S1")).orElseThrow();
        edited = ReviewFileEditor.removeFinding(edited, id("201-N1")).orElseThrow();
        InsertedFinding inserted = ReviewFileEditor.insertFinding(edited, retryFinding(Severity.WARNING))
                .orElseThrow();
        edited = ReviewFileEditor.setStatus(inserted.file(), id("201-W1"), Disposition.REGRESSED)
                .orElseThrow();
        edited = newHead(edited);
        NewLogEntry entry = new NewLogEntry(
                PASS_DATE,
                kind,
                NEW_HEAD,
                SKILL,
                Verdict.REQUEST_CHANGES,
                "Edits made in Skeptic on the new head.",
                rows(
                        edited,
                        LogRow.of(
                                id("201-W1"),
                                Disposition.REGRESSED,
                                "The shared bucket is back at `ExportLimiter.java:41`"),
                        LogRow.severityChange(
                                id("201-W2"), Disposition.OPEN, Severity.BLOCKER, "an NTP step stops every export"),
                        LogRow.of(
                                id("201-S1"),
                                Disposition.FIXED,
                                "The limit moved to configuration in `ExportConfig.java:9`"),
                        LogRow.of(
                                id("201-N1"),
                                Disposition.VOIDED,
                                "The message is quoted from the vendor library, so the earlier finding was wrong"),
                        LogRow.of(
                                inserted.id(),
                                Disposition.OPEN,
                                "Raised: `ExportRetry.java:33` bypasses the limiter")));
        return ReviewFileEditor.appendLogEntry(edited, entry).orElseThrow();
    }
}
