package dev.joao.skeptic.analyse.internal.signals;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** The parameters of a method from the index's readable signature, such as {@code List<X> list(long orgId, String q)}. */
final class Parameters {
    private static final Pattern ANNOTATION = Pattern.compile("@\\s*[\\w$.]+(\\s*\\([^()]*\\))?");
    private static final Pattern MODIFIER = Pattern.compile("\\bfinal\\b");
    private static final int MAX_SIGNATURE = 4096;

    /** One parameter: its type as written and its name. */
    record Parameter(String type, String name) {}

    private Parameters() {}

    /**
     * The parameters of the method named {@code name} in the signature, empty when the signature has no parameter
     * list after that name (or is too long to read).
     */
    static Optional<List<Parameter>> of(String signature, String name) {
        if (signature.length() > MAX_SIGNATURE) {
            return Optional.empty();
        }
        int at = signature.indexOf(name + "(");
        if (at < 0) {
            at = signature.indexOf('(');
            if (at < 0) {
                return Optional.empty();
            }
        } else {
            at += name.length();
        }
        int depth = 0;
        int end = -1;
        for (int i = at; i < signature.length(); i++) {
            char c = signature.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                end = i;
                break;
            }
        }
        if (end < 0) {
            return Optional.empty();
        }
        String list = signature.substring(at + 1, end);
        List<Parameter> out = new ArrayList<>();
        for (String part : splitTopLevel(list)) {
            String p = MODIFIER.matcher(ANNOTATION.matcher(part).replaceAll(" "))
                    .replaceAll(" ")
                    .strip();
            if (p.isEmpty()) {
                continue;
            }
            int space = lastSpace(p);
            if (space < 0) {
                out.add(new Parameter(p, ""));
            } else {
                out.add(new Parameter(
                        p.substring(0, space).strip(), p.substring(space + 1).strip()));
            }
        }
        return Optional.of(out);
    }

    private static int lastSpace(String p) {
        for (int i = p.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(p.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    /** Splits on commas outside angle brackets and parentheses. */
    private static List<String> splitTopLevel(String list) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c == '<' || c == '(') {
                depth++;
            } else if (c == '>' || c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                out.add(list.substring(start, i));
                start = i + 1;
            }
        }
        out.add(list.substring(start));
        return out;
    }
}
