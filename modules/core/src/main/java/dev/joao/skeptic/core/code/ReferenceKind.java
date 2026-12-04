package dev.joao.skeptic.core.code;

/** How one symbol refers to another. */
public enum ReferenceKind {
    CALL,
    CONSTRUCTOR_CALL,
    /** A method reference ({@code this::m}) or a lambda body passed on. Drawn as a {@code ref} edge. */
    METHOD_REF,
    FIELD_ACCESS,
    TYPE_USE
}
