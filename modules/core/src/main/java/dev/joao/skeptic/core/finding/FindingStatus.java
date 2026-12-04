package dev.joao.skeptic.core.finding;

/** The lifecycle of a finding in Skeptic. */
public enum FindingStatus {
    /** Submitted or added but not yet written to the review file. */
    DRAFT,
    OPEN,
    FIXED,
    NOT_RELEVANT,
    VOIDED,
    REGRESSED
}
