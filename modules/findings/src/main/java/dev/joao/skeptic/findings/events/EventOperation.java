package dev.joao.skeptic.findings.events;

/** What happened to a finding (finding-threads §4.2, OpenAPI {@code EventOperation}). */
public enum EventOperation {
    /** A submission (draft), a merge (file only), a human add. */
    CREATED,
    /** A review's merge that changed the finding: status, severity, text or id. */
    MERGED,
    /** A merge or carry that moved or lost the primary anchor and changed nothing else of the snapshot. */
    REANCHORED,
    /** A carry forward. */
    CARRIED_FORWARD,
    EDIT_MADE,
    EDIT_UNDONE,
    EDIT_REPLACED,
    /** An export, standalone or inside a review or carry. */
    EXPORTED,
    /** An export closed a pending edit because the file had closed its finding (W-2). */
    LAPSED,
    /** An export that numbered a human or accepted finding. */
    ID_ASSIGNED,
    /** A job's discard of its drafts. */
    DRAFT_DISCARDED,
    MESSAGE_POSTED,
    PROPOSAL_MADE,
    PROPOSAL_ACCEPTED,
    PROPOSAL_REJECTED,
    PROPOSAL_LAPSED,
    ROLLBACK_REQUESTED,
    /** A whole-file restore (THR-8, deferred). */
    FILE_RESTORED,
    /** An {@link Actor.Kind#UNATTRIBUTED} change, outside any recorded operation. */
    CHANGED
}
