package dev.joao.skeptic.analyse.signals;

/** The index sides a {@link SignalDetector} reads. */
public enum IndexNeed {
    /** The diff and the commits' files only. Runs whatever the index's state. */
    NONE,
    /** The index at the head. */
    HEAD,
    /** The index at the merge-base and at the head, or {@link dev.joao.skeptic.analyse.changes.ChangeSet}'s symbols. */
    BOTH
}
