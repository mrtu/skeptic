package dev.joao.skeptic.findings.edits;

/** Where an edit is ({@code pending_edit.state}). */
public enum EditState {
    /** Waiting for an export. */
    PENDING,
    /** Written into the review file by an export job or a review's own export. */
    EXPORTED,
    /** Undone by the user. */
    UNDONE,
    /**
     * Replaced by a later edit of the same kind, or lapsed: an export closed it because the review file had closed its
     * finding (wave M2b review, W-2), with the reason. A proposal lapses the same way when a merge or an export closes
     * its finding (THR-2).
     */
    REPLACED,
    /**
     * The agent's proposal, waiting for the user to accept it (then {@link #PENDING}) or reject it (finding-threads
     * §3.1). Invisible to the export, the review drafts and a review's plan.
     */
    PROPOSED,
    /** A proposal the user rejected, with the reason they gave, if any. */
    REJECTED
}
