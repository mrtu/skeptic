package dev.joao.skeptic.findings.anchors;

/** What happened to an anchor carried to another commit. */
public enum AnchorStatus {
    /** Same path and same lines at the target, with the same text. */
    MAPPED,
    /** Same text at the target, at other lines or under a renamed path. */
    MOVED,
    /** A line changed or was removed, the file was deleted, or a commit is unknown. The old anchor is kept. */
    LOST
}
