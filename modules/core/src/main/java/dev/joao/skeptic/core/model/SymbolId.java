package dev.joao.skeptic.core.model;

/**
 * A Java symbol id (DESIGN §9.3): {@code fqn} for types and {@code fqn#member} for members, where
 * methods carry their parameter erasures, e.g.
 * {@code io.netspring.Foo#bar(java.lang.String,int)}. Nested and anonymous types use {@code $}, and
 * lambdas use {@code $lambda<n>} in source order within their method. Ids are stable across commits
 * while the signature is unchanged.
 */
public record SymbolId(String value) implements Comparable<SymbolId> {
    public SymbolId {
        Checks.require(!value.isBlank(), "empty symbol id");
        Checks.require(value.chars().noneMatch(Character::isWhitespace), "whitespace in symbol id: " + value);
    }

    public static SymbolId of(String value) {
        return new SymbolId(value);
    }

    /** The type part, before {@code #}. */
    public String typeName() {
        int hash = value.indexOf('#');
        return hash < 0 ? value : value.substring(0, hash);
    }

    /** The member part after {@code #}, or empty for a type. */
    public String member() {
        int hash = value.indexOf('#');
        return hash < 0 ? "" : value.substring(hash + 1);
    }

    public boolean isType() {
        return value.indexOf('#') < 0;
    }

    /** A short label such as {@code Foo#bar} for display. */
    public String simpleName() {
        String type = typeName();
        String simple = type.substring(type.lastIndexOf('.') + 1);
        if (isType()) {
            return simple;
        }
        String m = member();
        int paren = m.indexOf('(');
        return simple + "#" + (paren < 0 ? m : m.substring(0, paren));
    }

    @Override
    public int compareTo(SymbolId other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value;
    }
}
