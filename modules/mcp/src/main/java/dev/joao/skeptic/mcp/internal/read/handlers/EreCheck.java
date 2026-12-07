package dev.joao.skeptic.mcp.internal.read.handlers;

import java.util.Optional;

/**
 * Finds the POSIX extended regex errors every {@code git grep -E} engine refuses: an unclosed or unopened
 * parenthesis, an unclosed bracket expression and an interval whose minimum exceeds its maximum. {@code git grep}
 * exits with an error for these, which {@code GitObjects.grep} cannot report, so the agent would read a typo as
 * "no matches" (wave 2a review, MCP-1 M7). Anything this check passes goes to git as given.
 */
final class EreCheck {
    private EreCheck() {}

    /** The problem with the pattern, or empty when none of the checked errors is present. */
    static Optional<String> problem(String pattern) {
        int depth = 0;
        int i = 0;
        while (i < pattern.length()) {
            char c = pattern.charAt(i);
            switch (c) {
                case '\\' -> i += 2;
                case '[' -> {
                    int end = bracketEnd(pattern, i);
                    if (end < 0) {
                        return Optional.of("the bracket expression at index " + i + " is not closed with ]");
                    }
                    i = end + 1;
                }
                case '(' -> {
                    depth++;
                    i++;
                }
                case ')' -> {
                    if (depth == 0) {
                        return Optional.of("the ) at index " + i + " has no matching (");
                    }
                    depth--;
                    i++;
                }
                case '{' -> {
                    Optional<String> bad = interval(pattern, i);
                    if (bad.isPresent()) {
                        return bad;
                    }
                    i++;
                }
                default -> i++;
            }
        }
        if (depth > 0) {
            return Optional.of(depth + (depth == 1 ? " ( is" : " ( are") + " not closed with )");
        }
        return Optional.empty();
    }

    /** Index of the {@code ]} closing the bracket expression opened at {@code start}, or -1. */
    private static int bracketEnd(String p, int start) {
        int i = start + 1;
        if (i < p.length() && p.charAt(i) == '^') {
            i++;
        }
        if (i < p.length() && p.charAt(i) == ']') {
            i++; // a leading ] is literal
        }
        while (i < p.length()) {
            char c = p.charAt(i);
            if (c == '[' && i + 1 < p.length() && ":.=".indexOf(p.charAt(i + 1)) >= 0) {
                String close = p.charAt(i + 1) + "]";
                int end = p.indexOf(close, i + 2);
                if (end < 0) {
                    return -1;
                }
                i = end + 2;
            } else if (c == ']') {
                return i;
            } else {
                i++;
            }
        }
        return -1;
    }

    /** An error for {@code {m,n}} with m greater than n. Other uses of a brace are left to git. */
    private static Optional<String> interval(String p, int start) {
        int close = p.indexOf('}', start);
        if (close < 0) {
            return Optional.empty();
        }
        String body = p.substring(start + 1, close);
        if (!body.matches("[0-9]{1,6},[0-9]{1,6}")) {
            return Optional.empty();
        }
        int comma = body.indexOf(',');
        int min = Integer.parseInt(body.substring(0, comma));
        int max = Integer.parseInt(body.substring(comma + 1));
        return min > max
                ? Optional.of("the interval {" + body + "} at index " + start + " has its minimum above its maximum")
                : Optional.empty();
    }
}
