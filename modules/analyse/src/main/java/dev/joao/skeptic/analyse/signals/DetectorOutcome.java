package dev.joao.skeptic.analyse.signals;

import java.util.List;

/**
 * How one detector's run went, so a kind with no signal is never read as clean when it did not look.
 *
 * @param kind the detector's kind
 * @param status whether it ran, and whether it looked at everything
 * @param signals how many signals it produced
 * @param notes why it was skipped or partial, or what failed. Empty for {@link Status#COMPLETE}
 */
public record DetectorOutcome(String kind, Status status, int signals, List<String> notes) {
    public DetectorOutcome {
        notes = List.copyOf(notes);
        if (signals < 0) {
            throw new IllegalArgumentException("negative signal count: " + signals);
        }
        if (status != Status.COMPLETE && notes.isEmpty()) {
            throw new IllegalArgumentException(status + " needs a reason: " + kind);
        }
        if (status == Status.COMPLETE && !notes.isEmpty()) {
            throw new IllegalArgumentException("a complete run has no notes: " + kind);
        }
    }

    /** How a detector's run went. */
    public enum Status {
        /** It ran and looked at everything it should. */
        COMPLETE,
        /** It ran but could not look at everything: its notes say what it left out. */
        PARTIAL,
        /** It did not run, because an index side it needs is not ready. */
        SKIPPED,
        /** It threw. Its signals are dropped and the note names the error. */
        FAILED
    }
}
