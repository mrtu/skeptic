package dev.joao.skeptic.analyse.changes;

/**
 * How a symbol changed between the merge-base and the head (DESIGN §6.3). A symbol paired across the two sides may
 * carry several kinds at once, such as {@link #SIGNATURE} and {@link #BODY}. {@link #ADDED} and {@link #REMOVED}
 * always stand alone.
 */
public enum ChangeKind {
    /** The symbol exists only at the head. */
    ADDED,
    /** The symbol exists only at the merge-base. */
    REMOVED,
    /** The code inside the declaration changed: statements, a field's initialiser, a type's own lines. */
    BODY,
    /**
     * The declared shape changed: return type, field type, parameter types, type parameters, throws, extends or
     * implements. A changed parameter list changes the symbol id (DESIGN §9.3), so both ids are given.
     */
    SIGNATURE,
    /** The modifiers changed, such as {@code public} to {@code private}, or {@code static} added. */
    VISIBILITY,
    /** The annotations on the declaration changed. */
    ANNOTATIONS,
    /** The symbol is now in another file, or its body is now under another type. */
    MOVED,
    /** A member of the same type with the same parameters and an equal body, under a new name. */
    RENAMED
}
