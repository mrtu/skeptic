package dev.joao.skeptic.graph.internal.export;

import dev.joao.skeptic.core.model.SymbolId;
import java.util.Optional;
import java.util.regex.Pattern;

/** The id rules of the export format: which ids it can carry, the overlay's name form, and parameter counts. */
public final class ExportIds {
    /**
     * The format's symbol id: a dotted Java name with {@code $} for nested types, or {@code ?}, then optionally
     * {@code #} and a member without whitespace or {@code #}. The builder's schemas use the same pattern, and their
     * {@code \w} is read as ASCII here, as a JSON Schema validator reads it.
     */
    public static final Pattern ID =
            Pattern.compile("^(?:[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*|\\?)(?:#[^\\s#]+)?$");

    /** A lambda's id ends so: {@code <member>$lambda<n>}. */
    private static final Pattern LAMBDA = Pattern.compile("\\$lambda\\d+$");

    /** The prefix of an unresolved call's target, {@code ?#name(argCount)}. */
    static final String UNRESOLVED = "?#";

    private ExportIds() {}

    /** True when the format can carry {@code id} as a symbol: it matches {@link #ID} and is not a bare {@code ?}. */
    public static boolean portable(SymbolId id) {
        return !id.value().equals("?") && ID.matcher(id.value()).matches();
    }

    /** True when the format can carry {@code id} as an edge's target: a symbol, or an unresolved call. */
    static boolean portableTarget(SymbolId id) {
        return portable(id) || id.value().startsWith(UNRESOLVED);
    }

    /**
     * The simple type names of a type id joined by dots, {@code io.x.Outer$Inner} to {@code Outer.Inner}. Empty for
     * anonymous and local types ({@code Outer$1}, {@code Outer$1Local}), which no overlay entry can name.
     */
    static Optional<String> simpleTypePath(String typeId) {
        String simple = typeId.substring(typeId.lastIndexOf('.') + 1);
        String[] parts = simple.split("\\$", -1);
        for (String part : parts) {
            if (part.isEmpty() || Character.isDigit(part.charAt(0))) {
                return Optional.empty();
            }
        }
        return Optional.of(String.join(".", parts));
    }

    /**
     * The overlay's {@code name} form of a type, method, constructor or field id: {@code Outer.Inner.member}, no
     * package and no parameters, {@code Foo.Foo} for a constructor. Empty for lambdas, unresolved targets, members of
     * anonymous and local types, and initialisers ({@code <clinit>}).
     */
    public static Optional<String> overlayName(SymbolId id) {
        if (id.value().startsWith("?") || LAMBDA.matcher(id.value()).find()) {
            return Optional.empty();
        }
        Optional<String> type = simpleTypePath(id.typeName());
        if (type.isEmpty() || id.isType()) {
            return type;
        }
        String member = memberName(id);
        if (member.isEmpty() || member.startsWith("<")) {
            return Optional.empty();
        }
        return Optional.of(type.get() + "." + member);
    }

    /** The member's name, before its parameters: {@code io.x.Foo#bar(int)} to {@code bar}. */
    static String memberName(SymbolId id) {
        String member = id.member();
        int paren = member.indexOf('(');
        return paren < 0 ? member : member.substring(0, paren);
    }

    /** The number of parameters a method or constructor id lists, empty for an id without a parameter list. */
    public static Optional<Integer> parameterCount(SymbolId id) {
        String member = id.member();
        int open = member.indexOf('(');
        int close = member.lastIndexOf(')');
        if (open < 0 || close < open) {
            return Optional.empty();
        }
        String parameters = member.substring(open + 1, close);
        if (parameters.isEmpty()) {
            return Optional.of(0);
        }
        return Optional.of((int) parameters.chars().filter(c -> c == ',').count() + 1);
    }
}
