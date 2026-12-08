package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import java.nio.file.Path;

/**
 * One export of a PR's pending edits.
 *
 * @param reviewFile the PR's review file in {@code pr-analysis}, which must exist
 * @param job the export job, recorded on every edit it writes and on the dispositions it logs
 * @param kind the log entry kind. {@code HUMAN_PASS} (DESIGN §7.8). {@code RE_REVIEW} is there only because
 *     {@code review_lint.py} accepts {@code human pass} once skill edit 2 (SKL-2) lands: until then a caller that must
 *     pass the real lint may export as a re-review. {@code INITIAL_REVIEW} is refused
 */
public record ExportRequest(PrNumber pr, Path reviewFile, JobId job, LogEntryKind kind) {
    public ExportRequest {
        if (kind == LogEntryKind.INITIAL_REVIEW) {
            throw new IllegalArgumentException("an export appends to an existing log, never an initial review");
        }
    }

    /** An export as a {@code human pass}. */
    public static ExportRequest humanPass(PrNumber pr, Path reviewFile, JobId job) {
        return new ExportRequest(pr, reviewFile, job, LogEntryKind.HUMAN_PASS);
    }
}
