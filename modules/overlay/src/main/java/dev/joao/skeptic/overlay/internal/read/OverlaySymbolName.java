package dev.joao.skeptic.overlay.internal.read;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A symbol id as the index writes it (DESIGN §9.3), split for the join: {@code fqn}, {@code fqn#member} or
 * {@code fqn#member(params)}. Nested types match whether written with {@code $} or {@code .}, and parameters match on
 * their simple type names, so {@code (DataFetchingEnvironment)} matches {@code (graphql.schema.DataFetchingEnvironment)}.
 *
 * @param type the type with {@code $} written as {@code .}
 * @param member the member name, empty for a type
 * @param params the parameters' simple type names, absent when not written
 */
public record OverlaySymbolName(String type, String member, Optional<List<String>> params) {
    private static final Pattern MEMBER = Pattern.compile("[\\p{L}\\p{N}_$<>]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public OverlaySymbolName {
        params = params.map(List::copyOf);
    }

    /**
     * Parses a symbol, or empty when it is not one, including lambdas ({@code m(..)$lambda1}) and anything over
     * {@link Text#MAX_NAME_CHARS} characters, the limit the overlay's own symbols are cut to. The type is checked
     * one character at a time, never by a regular expression that recurses per segment.
     */
    public static Optional<OverlaySymbolName> parse(String raw) {
        if (raw.length() > Text.MAX_NAME_CHARS) {
            return Optional.empty();
        }
        String s = WHITESPACE.matcher(raw).replaceAll("");
        int hash = s.indexOf('#');
        String type = (hash < 0 ? s : s.substring(0, hash)).replace('$', '.');
        if (!isType(type)) {
            return Optional.empty();
        }
        if (hash < 0) {
            return Optional.of(new OverlaySymbolName(type, "", Optional.empty()));
        }
        String member = s.substring(hash + 1);
        int paren = member.indexOf('(');
        String name = paren < 0 ? member : member.substring(0, paren);
        if (!MEMBER.matcher(name).matches()) {
            return Optional.empty();
        }
        if (paren < 0) {
            return Optional.of(new OverlaySymbolName(type, name, Optional.empty()));
        }
        if (member.indexOf(')') != member.length() - 1) {
            return Optional.empty();
        }
        String inside = member.substring(paren + 1, member.length() - 1);
        List<String> simple = inside.isEmpty()
                ? List.of()
                : Arrays.stream(splitTopLevel(inside))
                        .map(OverlaySymbolName::simpleType)
                        .toList();
        return Optional.of(new OverlaySymbolName(type, name, Optional.of(simple)));
    }

    /** The key entries are looked up by: {@code type} or {@code type#member}, without parameters. */
    public String key() {
        return member.isEmpty() ? type : type + "#" + member;
    }

    /**
     * The key overlay entries are found by, which name types by simple names only: the innermost type's simple name,
     * and {@code #member} for a member. See {@link EntryName#key()}.
     */
    public String simpleKey() {
        String simple = type.substring(type.lastIndexOf('.') + 1);
        return member.isEmpty() ? simple : simple + "#" + member;
    }

    public boolean isType() {
        return member.isEmpty();
    }

    /** Dot-separated segments, none empty, of letters, numbers, {@code _} and {@code $}. */
    private static boolean isType(String type) {
        boolean segmentStart = true;
        int i = 0;
        while (i < type.length()) {
            int cp = type.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '.') {
                if (segmentStart) {
                    return false;
                }
                segmentStart = true;
            } else if (Character.isLetter(cp) || isNumber(cp) || cp == '_' || cp == '$') {
                segmentStart = false;
            } else {
                return false;
            }
        }
        return !segmentStart;
    }

    private static boolean isNumber(int cp) {
        int category = Character.getType(cp);
        return category == Character.DECIMAL_DIGIT_NUMBER
                || category == Character.LETTER_NUMBER
                || category == Character.OTHER_NUMBER;
    }

    private static String[] splitTopLevel(String params) {
        // Generic arguments may hold commas: drop them first
        StringBuilder out = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < params.length(); i++) {
            char c = params.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0) {
                out.append(c);
            }
        }
        return out.toString().split(",", -1);
    }

    private static String simpleType(String param) {
        String p = param.replace("...", "[]").replace('$', '.');
        return p.substring(p.lastIndexOf('.') + 1);
    }
}
