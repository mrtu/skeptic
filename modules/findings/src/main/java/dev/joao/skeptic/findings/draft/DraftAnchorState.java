package dev.joao.skeptic.findings.draft;

/**
 * Where a comment's lines stand at the latest synced head (OpenAPI {@code AnchorState}), from FIN-2's remap. A
 * comment's lines carry no history of their own, so a changed line is {@code LOST}: {@code CODE_CHANGED} and
 * {@code NO_ANCHOR} are the contract's values for findings and are never given to a comment.
 */
public enum DraftAnchorState {
    UNCHANGED,
    CODE_CHANGED,
    MOVED,
    LOST,
    NO_ANCHOR
}
