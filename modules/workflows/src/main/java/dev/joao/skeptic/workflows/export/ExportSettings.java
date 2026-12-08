package dev.joao.skeptic.workflows.export;

import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import java.nio.file.Path;

/**
 * Where the export finds review files and the log entry kind it writes.
 *
 * @param reviewsDir {@code pr-analysis}, where the review handler promotes review files ({@code ReviewSettings})
 * @param kind {@code HUMAN_PASS} (DESIGN §7.8). {@code RE_REVIEW} only for a test that must pass the real
 *     {@code review_lint.py} before SKL-2. Never {@code INITIAL_REVIEW}
 */
public record ExportSettings(Path reviewsDir, LogEntryKind kind) {
    public ExportSettings {
        if (kind == LogEntryKind.INITIAL_REVIEW) {
            throw new IllegalArgumentException("an export appends to an existing log, never an initial review");
        }
    }

    /** Exports as a {@code human pass}. */
    public static ExportSettings humanPass(Path reviewsDir) {
        return new ExportSettings(reviewsDir, LogEntryKind.HUMAN_PASS);
    }
}
