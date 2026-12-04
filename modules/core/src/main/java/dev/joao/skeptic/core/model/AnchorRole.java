package dev.joao.skeptic.core.model;

/** What an anchor marks within a finding. */
public enum AnchorRole {
    /** Where the problem is. Inside the diff unless the finding is pre-existing. */
    PRIMARY,
    /** Supporting evidence elsewhere. */
    RELATED
}
