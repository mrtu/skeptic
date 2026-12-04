package dev.joao.skeptic.core.git;

/** How a file changed between two commits. */
public enum ChangeType {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED,
    COPIED
}
