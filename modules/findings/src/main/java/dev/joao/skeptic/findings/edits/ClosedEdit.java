package dev.joao.skeptic.findings.edits;

import dev.joao.skeptic.core.job.JobId;
import java.time.Instant;
import java.util.Optional;

/**
 * An edit that is no longer pending, and how it ended (wave M2c review, F13-2): the UI shows an edit that lapsed
 * inside a review's own export, which nothing else names. A rejected proposal is one too (THR-2).
 *
 * @param state {@code EXPORTED}, {@code UNDONE}, {@code REPLACED} or {@code REJECTED}, never {@code PENDING} or
 *     {@code PROPOSED}
 * @param closedBy who undid or rejected it, or the job that exported it or closed it as lapsed
 * @param closedAt when it was closed
 * @param exportedBy the job that wrote it into the review file, for an exported edit
 * @param reason why an export or a merge closed it, for a lapsed edit ({@code pending_edit.closed_reason}). Empty for
 *     an edit undone, exported, rejected or replaced by a later edit
 * @param rejectReason why the user rejected a proposal, if they said. Untrusted
 */
public record ClosedEdit(
        PendingEdit edit,
        EditState state,
        String closedBy,
        Instant closedAt,
        Optional<JobId> exportedBy,
        Optional<String> reason,
        Optional<String> rejectReason) {

    public ClosedEdit {
        if (state == EditState.PENDING || state == EditState.PROPOSED) {
            throw new IllegalArgumentException("a closed edit is not pending");
        }
    }

    /** An edit closed with no reject reason. */
    public ClosedEdit(
            PendingEdit edit,
            EditState state,
            String closedBy,
            Instant closedAt,
            Optional<JobId> exportedBy,
            Optional<String> reason) {
        this(edit, state, closedBy, closedAt, exportedBy, reason, Optional.empty());
    }

    /** Whether an export or a merge closed it because its finding was closed. */
    public boolean lapsed() {
        return state == EditState.REPLACED && reason.isPresent();
    }
}
