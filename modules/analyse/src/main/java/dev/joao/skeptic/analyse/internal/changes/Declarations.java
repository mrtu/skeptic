package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Normalises a declaration's source text so that formatting and comments never read as a change, and splits it into
 * the part after the parameters (throws, extends, implements) and the body.
 */
final class Declarations {
    /** Modifier keywords the index writes at the start of a signature. */
    private static final Set<String> MODIFIERS = Set.of(
            "public",
            "protected",
            "private",
            "static",
            "final",
            "abstract",
            "synchronized",
            "native",
            "transient",
            "volatile",
            "strictfp",
            "default",
            "sealed",
            "non-sealed");

    private Declarations() {}

    /**
     * A declaration's own text, normalised.
     *
     * @param raw the text with comments kept, whitespace squeezed
     * @param tail what follows the name and parameters up to the body: throws for a method, type parameters, extends,
     *     implements and record components for a type
     * @param body the code from the opening brace, or a field's initialiser, comments dropped
     */
    record Declaration(String raw, String tail, String body) {}

    /** Splits a declaration's own source text (members nested in it already left out). */
    static Declaration of(SymbolFact symbol, String source) {
        String raw = normalise(source, true);
        String code = normalise(source, false);
        int start = afterAnnotations(code);
        return switch (symbol.kind()) {
            case METHOD, CONSTRUCTOR -> callable(raw, code, start, callableName(symbol));
            case FIELD -> field(raw, code, start, symbol.name());
            default -> type(raw, code, start, symbol.name());
        };
    }

    /**
     * The declared shape from the index's signature: modifiers, the name and parameter names left out, so a change
     * of return type, parameter types, field type, type kind or type parameters shows.
     */
    static String shape(SymbolFact symbol) {
        String sig = withoutModifiers(symbol.signature());
        if (symbol.kind().isCallable()) {
            int open = sig.indexOf('(');
            int close = sig.lastIndexOf(')');
            if (open < 0 || close < open) {
                return sig;
            }
            String prefix = sig.substring(0, open).trim();
            String returnType = prefix.substring(0, prefix.lastIndexOf(' ') + 1).trim();
            List<String> types = new ArrayList<>();
            for (String parameter : splitTopLevel(sig.substring(open + 1, close))) {
                String p = parameter.trim();
                types.add(p.substring(0, Math.max(p.lastIndexOf(' '), 0)).trim());
            }
            return returnType + "(" + String.join(",", types) + ")";
        }
        if (symbol.kind() == SymbolKind.FIELD) {
            return sig.substring(0, Math.max(sig.lastIndexOf(' '), 0)).trim();
        }
        return wordPattern(symbol.name()).matcher(sig).replaceFirst("").trim();
    }

    private static String withoutModifiers(String signature) {
        String sig = signature.trim();
        while (true) {
            int space = sig.indexOf(' ');
            if (space < 0 || !MODIFIERS.contains(sig.substring(0, space))) {
                return sig;
            }
            sig = sig.substring(space + 1);
        }
    }

    /** Splits at commas outside angle brackets and parentheses. */
    private static List<String> splitTopLevel(String text) {
        List<String> parts = new ArrayList<>();
        if (text.isBlank()) {
            return parts;
        }
        int depth = 0;
        int from = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<' || c == '(') {
                depth++;
            } else if (c == '>' || c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(text.substring(from, i));
                from = i + 1;
            }
        }
        parts.add(text.substring(from));
        return parts;
    }

    private static String callableName(SymbolFact symbol) {
        if (symbol.kind() != SymbolKind.CONSTRUCTOR) {
            return symbol.name();
        }
        String type = symbol.id().typeName();
        return type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1);
    }

    private static Declaration callable(String raw, String code, int start, String name) {
        Matcher m = Pattern.compile("(?<![\\w$])" + Pattern.quote(name) + "\\(").matcher(code);
        if (!m.find(start)) {
            return new Declaration(raw, "", code);
        }
        int close = closing(code, m.end() - 1);
        if (close < 0) {
            return new Declaration(raw, "", code);
        }
        int body = firstOf(code, close + 1, "{;");
        if (body < 0) {
            return new Declaration(raw, code.substring(close + 1), "");
        }
        String tail = code.substring(close + 1, body);
        return new Declaration(raw, tail, code.charAt(body) == '{' ? code.substring(body) : "");
    }

    private static Declaration field(String raw, String code, int start, String name) {
        Matcher m = wordPattern(name).matcher(code);
        if (!m.find(start)) {
            return new Declaration(raw, "", code);
        }
        int equals = firstOf(code, m.end(), "=;,");
        boolean initialised = equals >= 0 && code.charAt(equals) == '=';
        return new Declaration(raw, "", initialised ? code.substring(equals) : "");
    }

    private static Declaration type(String raw, String code, int start, String name) {
        Matcher m = wordPattern(name).matcher(code);
        if (!m.find(start)) {
            return new Declaration(raw, "", code);
        }
        int brace = firstOf(code, m.end(), "{");
        if (brace < 0) {
            return new Declaration(raw, code.substring(m.end()), "");
        }
        return new Declaration(raw, code.substring(m.end(), brace), code.substring(brace));
    }

    private static Pattern wordPattern(String name) {
        return Pattern.compile("(?<![\\w$])" + Pattern.quote(name) + "(?![\\w$])");
    }

    /** The index after the leading annotations, each with its arguments. */
    private static int afterAnnotations(String code) {
        int i = 0;
        while (i < code.length() && code.charAt(i) == '@' && !code.startsWith("@interface", i)) {
            i++;
            while (i < code.length() && (isWord(code.charAt(i)) || code.charAt(i) == '.')) {
                i++;
            }
            if (i < code.length() && code.charAt(i) == '(') {
                int close = closing(code, i);
                if (close < 0) {
                    return code.length();
                }
                i = close + 1;
            }
            if (i < code.length() && code.charAt(i) == ' ') {
                i++;
            }
        }
        return i;
    }

    /** The index of the parenthesis closing the one at {@code open}, skipping literals, or -1. */
    private static int closing(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '"' || c == '\'') {
                i = literalEnd(code, i);
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /** The first index at or after {@code from} of one of {@code chars} outside parentheses and literals, or -1. */
    private static int firstOf(String code, int from, String chars) {
        int depth = 0;
        for (int i = from; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '"' || c == '\'') {
                i = literalEnd(code, i);
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && chars.indexOf(c) >= 0) {
                return i;
            }
        }
        return -1;
    }

    /** The index of the last character of the literal starting at {@code start}. */
    private static int literalEnd(String code, int start) {
        if (code.startsWith("\"\"\"", start)) {
            int end = code.indexOf("\"\"\"", start + 3);
            return end < 0 ? code.length() - 1 : end + 2;
        }
        char quote = code.charAt(start);
        for (int i = start + 1; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == quote || c == '\n') {
                return i;
            }
        }
        return code.length() - 1;
    }

    /**
     * Squeezes whitespace outside literals: a run of it becomes one space between two word characters and nothing
     * elsewhere. Comments are dropped unless kept, and then squeezed like code.
     */
    static String normalise(String source, boolean keepComments) {
        StringBuilder out = new StringBuilder(source.length());
        boolean space = false;
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (!keepComments && source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
                space = true;
            } else if (!keepComments && source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
                space = true;
            } else if (c == '"' || c == '\'') {
                int end = literalEnd(source, i);
                out.append(source, i, end + 1);
                space = false;
                i = end + 1;
            } else if (Character.isWhitespace(c)) {
                space = true;
                i++;
            } else {
                if (space && !out.isEmpty() && isWord(out.charAt(out.length() - 1)) && isWord(c)) {
                    out.append(' ');
                }
                space = false;
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}
