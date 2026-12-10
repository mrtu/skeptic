package dev.joao.skeptic.analyse.internal.changes;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compares the index's annotation names of two declarations. The index writes a name as resolved or as written, so one
 * side may say {@code org.junit.jupiter.api.Test} and the other {@code Test} for the same annotation when a jar did
 * not resolve. Names are compared by simple name, and qualified names must agree only where both sides qualify them.
 * Order never matters.
 */
final class Annotations {
    private Annotations() {}

    static boolean same(List<String> base, List<String> head) {
        if (!simpleNames(base).equals(simpleNames(head))) {
            return false;
        }
        Map<String, Set<String>> qualifiedBase = qualified(base);
        Map<String, Set<String>> qualifiedHead = qualified(head);
        for (Map.Entry<String, Set<String>> e : qualifiedBase.entrySet()) {
            Set<String> other = qualifiedHead.get(e.getKey());
            if (other != null && !other.equals(e.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static List<String> simpleNames(List<String> names) {
        return names.stream().map(Annotations::simple).sorted().toList();
    }

    private static Map<String, Set<String>> qualified(List<String> names) {
        Map<String, Set<String>> out = new HashMap<>();
        for (String name : names) {
            if (name.indexOf('.') >= 0) {
                out.computeIfAbsent(simple(name), k -> new TreeSet<>()).add(name);
            }
        }
        return out;
    }

    private static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
