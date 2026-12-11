package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.core.plan.Signal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What one detector run found and what it left out, both capped: at {@link #MAX_SIGNALS} signals the rest are dropped
 * with a note, and at {@link #MAX_NOTES} notes the rest are counted.
 */
final class Notes {
    static final int MAX_SIGNALS = 500;
    static final int MAX_NOTES = 20;

    private final List<Signal> signals = new ArrayList<>();
    private final Set<String> notes = new LinkedHashSet<>();
    private int droppedSignals;
    private int droppedNotes;
    private boolean stopped;

    /** Adds a signal, or counts it as dropped once the cap is reached. */
    void add(Signal signal) {
        if (signals.size() < MAX_SIGNALS) {
            signals.add(signal);
        } else {
            droppedSignals++;
        }
    }

    /** True once the signal cap is reached, so a detector can stop looking. The cut is then noted. */
    boolean full() {
        if (signals.size() >= MAX_SIGNALS) {
            stopped = true;
        }
        return stopped;
    }

    /** Adds a note of something left out. A note already given is not repeated. */
    void add(String note) {
        if (notes.contains(note)) {
            return;
        }
        if (notes.size() < MAX_NOTES) {
            notes.add(note);
        } else {
            droppedNotes++;
        }
    }

    Detection detection() {
        List<String> out = new ArrayList<>(notes);
        if (droppedSignals > 0) {
            out.add("cut at " + MAX_SIGNALS + " signals, " + droppedSignals + " more dropped");
        } else if (stopped) {
            out.add("cut at " + MAX_SIGNALS + " signals, the rest not looked for");
        }
        if (droppedNotes > 0) {
            out.add(droppedNotes + " more notes");
        }
        return new Detection(signals, out);
    }
}
