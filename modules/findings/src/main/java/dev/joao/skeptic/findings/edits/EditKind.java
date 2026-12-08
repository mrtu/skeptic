package dev.joao.skeptic.findings.edits;

/** The five kinds of edit (DESIGN §7.8, OpenAPI {@code PendingEdit.kind} in lower case). */
public enum EditKind {
    /** A finding the user added at an anchor. */
    ADD,
    /** A draft the agent submitted but did not write, accepted into the review file. */
    ACCEPT,
    /** A finding voided, which leaves the Findings section (R024). */
    VOID,
    /** A severity change, which keeps the id and its section and is recorded as a log row (R014, R041). */
    SEVERITY,
    /** A new title, body or both. */
    TEXT
}
