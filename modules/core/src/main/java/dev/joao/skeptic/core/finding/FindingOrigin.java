package dev.joao.skeptic.core.finding;

/** Where a finding came from. */
public enum FindingOrigin {
    /** Parsed from the review file. */
    FILE,
    /** Submitted by the agent through MCP. */
    SUBMISSION,
    /** Added by the user in the UI. */
    HUMAN
}
