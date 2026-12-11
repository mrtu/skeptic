package dev.joao.skeptic.findings.edits;

/** The kinds of edit (DESIGN §7.8, finding-threads §3.1, OpenAPI {@code PendingEdit.kind} in lower case). */
public enum EditKind {
    /** A finding the user added at an anchor. */
    ADD,
    /** A draft the agent submitted but did not write, accepted into the review file. */
    ACCEPT,
    /** A finding voided, which leaves the Findings section (R024). */
    VOID,
    /** A severity change, which keeps the id and its section and is recorded as a log row (R014, R041). */
    SEVERITY,
    /** A new title, body or both, and supporting {@code RELATED} anchors (evidence). */
    TEXT,
    /** A new primary anchor and the {@code Where} that names it (THR-2): an {@link EditPayload.Text} with one. */
    ANCHOR,
    /**
     * A closed finding written back into the Findings section under its own id, with an {@code Open} log row
     * "Reopened by the reviewer" (THR-2): an {@link EditPayload.Accept} with a reason.
     */
    REOPEN
}
