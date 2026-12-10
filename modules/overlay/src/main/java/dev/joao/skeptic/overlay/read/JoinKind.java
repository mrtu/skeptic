package dev.joao.skeptic.overlay.read;

/** How an overlay entry was joined to a symbol. */
public enum JoinKind {
    /** Through the index at the viewed commit: the file and the declaration match. */
    INDEX,
    /**
     * By type and member name only, because the viewed commit is not indexed (or the index is busy, or the symbol is
     * not in it). Show it as a guess.
     */
    NAME
}
