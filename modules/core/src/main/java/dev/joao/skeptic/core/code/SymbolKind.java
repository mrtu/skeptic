package dev.joao.skeptic.core.code;

/** What a symbol declares. */
public enum SymbolKind {
    CLASS,
    INTERFACE,
    ENUM,
    RECORD,
    ANNOTATION,
    ANONYMOUS_CLASS,
    METHOD,
    CONSTRUCTOR,
    FIELD,
    LAMBDA;

    public boolean isType() {
        return ordinal() <= ANONYMOUS_CLASS.ordinal();
    }

    public boolean isCallable() {
        return this == METHOD || this == CONSTRUCTOR || this == LAMBDA;
    }
}
