package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.SignalRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The loops of a stretch of lexed Java code, found lexically: {@code for}, {@code while} and {@code do} statements,
 * and calls such as {@code .forEach(...)} whose function argument runs once per element (the rules'
 * {@code loopMethods}). A heuristic: it reads brackets and keywords, not types, so {@code map} on an {@code Optional}
 * counts as a loop.
 */
final class Loops {
    /**
     * A loop: code from {@code start} to {@code end} (offsets, end exclusive) may run once per iteration.
     *
     * @param label what the loop is, such as {@code for loop} or {@code .forEach(...)}
     * @param headerLine the 1-based line of its keyword or method name
     */
    record Loop(String label, int headerLine, int start, int end) {
        boolean contains(int offset) {
            return offset >= start && offset < end;
        }
    }

    private final List<Loop> loops;

    private Loops(List<Loop> loops) {
        this.loops = List.copyOf(loops);
    }

    /** The loops between two offsets of the text. Time is linear in the stretch's length. */
    static Loops in(JavaText text, int from, int to, SignalRules rules) {
        List<Loop> out = new ArrayList<>();
        // Statement ends of brace-less bodies are found by a scan, bounded so nested ones can't make it quadratic
        int[] budget = {4 * (to - from) + 4096};
        int i = from;
        while (i < to) {
            if (!JavaText.isWord(text.code(i)) || (i > from && JavaText.isWord(text.code(i - 1)))) {
                i++;
                continue;
            }
            int end = i;
            while (end < to && JavaText.isWord(text.code(end))) {
                end++;
            }
            String word = text.code(i, end);
            int before = text.skipSpaceBack(i, from);
            boolean qualified = before >= 0 && text.code(before) == '.';
            int open = text.skipSpace(end, to);
            boolean call = open < to && text.code(open) == '(' && text.matching(open) > open;
            int line = text.lineOf(i);
            if (!qualified && (word.equals("for") || word.equals("while")) && call) {
                int close = text.matching(open);
                int bodyEnd = bodyEnd(text, close + 1, to, budget);
                // A while condition runs on every iteration, a for header's iterable or initialiser does not
                int start = word.equals("while") ? open : close + 1;
                out.add(new Loop(word + " loop", line, start, bodyEnd));
            } else if (!qualified && word.equals("do")) {
                int brace = text.skipSpace(end, to);
                if (brace < to && text.code(brace) == '{' && text.matching(brace) > brace) {
                    out.add(new Loop("do loop", line, brace, text.matching(brace) + 1));
                }
            } else if (qualified && call && rules.isLoopMethod(word)) {
                out.add(new Loop("." + word + "(...)", line, open, text.matching(open) + 1));
            }
            i = end;
        }
        return new Loops(out);
    }

    /** The end of the body that starts after {@code from}: a block, an empty statement or one statement. */
    private static int bodyEnd(JavaText text, int from, int to, int[] budget) {
        int b = text.skipSpace(from, to);
        if (b >= to) {
            return to;
        }
        if (text.code(b) == '{' && text.matching(b) > b) {
            return Math.min(text.matching(b) + 1, to);
        }
        int i = b;
        while (i < to && budget[0]-- > 0) {
            char c = text.code(i);
            if (c == ';') {
                return i + 1;
            }
            if ((c == '(' || c == '{' || c == '[') && text.matching(i) > i) {
                i = text.matching(i) + 1;
            } else {
                i++;
            }
        }
        // Out of budget, the body is taken as empty rather than as everything after the loop
        return budget[0] > 0 ? to : b;
    }

    /** The innermost loop holding an offset: the one that starts last. */
    Optional<Loop> around(int offset) {
        Loop best = null;
        for (Loop loop : loops) {
            if (loop.contains(offset) && (best == null || loop.start() >= best.start())) {
                best = loop;
            }
        }
        return Optional.ofNullable(best);
    }

    boolean isEmpty() {
        return loops.isEmpty();
    }
}
