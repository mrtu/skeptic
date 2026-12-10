package dev.joao.skeptic.findings.draft;

/** Who wrote a part of a draft (OpenAPI {@code DraftOrigin}). */
public enum DraftOrigin {
    /** As generated from the review file. */
    AGENT,
    /** Added by the user. */
    HUMAN,
    /** Generated, then changed by the user. */
    EDITED
}
