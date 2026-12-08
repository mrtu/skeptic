package dev.joao.skeptic.core.code;

/** How one symbol refers to another. */
public enum ReferenceKind {
    CALL,
    /**
     * A call or method reference through {@code super} ({@code super.m()}, {@code I.super.m()}, {@code super::m}).
     * It is bound statically to the method named, so {@code CodeIntel} never expands it to overrides.
     */
    SUPER_CALL,
    CONSTRUCTOR_CALL,
    /** A method reference ({@code this::m}) or a lambda body passed on. Drawn as a {@code ref} edge. */
    METHOD_REF,
    FIELD_ACCESS,
    TYPE_USE,
    /** Edge from an enclosing method to a lambda it contains, positioned at the lambda's {@code ->} or start. */
    CONTAINS_LAMBDA,
    /** Edge from an enclosing method to an anonymous class it contains, positioned at the {@code new} keyword. */
    CONTAINS_CLASS
}
