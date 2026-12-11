package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import java.util.BitSet;
import java.util.Collections;
import java.util.OptionalInt;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The head lines of one file's diff that changed: the lines added, and the lines next to which lines were removed.
 *
 * @param added the head lines added, with their text, in line order
 * @param touched the added lines, plus for every run of removed lines the head line that follows it in the hunk (or
 *     the one before it at the hunk's end), so a block emptied by a removal counts as changed
 */
record HeadLines(SortedMap<Integer, String> added, BitSet addedLines, BitSet touched) {
    static HeadLines of(FileDiff file) {
        SortedMap<Integer, String> added = new TreeMap<>();
        BitSet addedLines = new BitSet();
        BitSet touched = new BitSet();
        for (Hunk hunk : file.hunks()) {
            boolean pendingRemoval = false;
            int lastHead = -1;
            for (DiffLine line : hunk.lines()) {
                if (line.kind() == DiffLine.Kind.REMOVED) {
                    pendingRemoval = true;
                    continue;
                }
                OptionalInt head = line.headLine();
                if (head.isEmpty()) {
                    continue;
                }
                int h = head.getAsInt();
                if (line.kind() == DiffLine.Kind.ADDED) {
                    added.put(h, line.text());
                    addedLines.set(h);
                    touched.set(h);
                }
                if (pendingRemoval) {
                    touched.set(h);
                    pendingRemoval = false;
                }
                lastHead = h;
            }
            if (pendingRemoval) {
                touched.set(lastHead > 0 ? lastHead : Math.max(hunk.headStart(), 1));
            }
        }
        return new HeadLines(Collections.unmodifiableSortedMap(added), addedLines, touched);
    }

    /** True when the 1-based head line was added. */
    boolean isAdded(int line) {
        return line > 0 && addedLines.get(line);
    }

    /** True when any head line from {@code first} to {@code last}, inclusive, is touched. */
    boolean touches(int first, int last) {
        int next = touched.nextSetBit(Math.max(first, 0));
        return next >= 0 && next <= last;
    }

    /** True when any head line from {@code first} to {@code last}, inclusive, was added. */
    boolean adds(int first, int last) {
        int next = addedLines.nextSetBit(Math.max(first, 0));
        return next >= 0 && next <= last;
    }
}
