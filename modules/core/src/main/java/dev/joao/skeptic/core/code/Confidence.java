package dev.joao.skeptic.core.code;

/** How sure an edge is (DESIGN §9.4). */
public enum Confidence {
    /** The compiler resolved the binding. */
    RESOLVED,
    /** A possible call through an interface or superclass method, marked "via". */
    DISPATCH,
    /** A fallback match by name, drawn dashed. */
    NAME
}
