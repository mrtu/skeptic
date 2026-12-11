package dev.joao.skeptic.findings.edits;

/** Who an edit started with ({@code pending_edit.origin}, finding-threads §3.1). */
public enum EditOrigin {
    /** The user made it. */
    USER,
    /** The agent proposed it in an {@code ASK} job, and it stays {@link EditState#PROPOSED} until the user decides. */
    AGENT_PROPOSAL,
    /** A rollback the user asked for planned it (finding-threads §5.1). */
    ROLLBACK
}
