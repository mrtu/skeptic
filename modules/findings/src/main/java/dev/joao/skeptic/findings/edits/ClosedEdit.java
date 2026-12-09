package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.job.JobId;
import java.time.Instant;
import java.util.Optional;

/**
 * An edit that is no longer pending, and how it ended (wave M2c review, F13-2): the UI shows an edit that lapsed
 * inside a review's own export, which nothing else names.
 *
 * @param state {@code EXPORTED}, {@code UNDONE} or {@code REPLACED}, never {@code PENDING}
 * @param closedBy who undid it, or the job that exported it or closed it as lapsed
 * @param closedAt when it was closed
 * @param exportedBy the job that wrote it into the review file, for an exported edit
 * @param reason why an export closed it, for a lapsed edit ({@code pending_edit.closed_reason}). Empty for an edit
 *     undone, exported or replaced by a later edit
 */
public record ClosedEdit(
        PendingEdit edit,
        EditState state,
        String closedBy,
        Instant closedAt,
        Optional<JobId> exportedBy,
        Optional<String> reason) {

    public ClosedEdit {
        if (state == EditState.PENDING) {
            throw new IllegalArgumentException("a closed edit is not pending");
        }
    }

    /** Whether an export closed it because the review file had closed its finding. */
    public boolean lapsed() {
        return reason.isPresent();
    }
}
