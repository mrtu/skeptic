package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.core.plan.Signal;
import java.util.List;

/**
 * What one detector found.
 *
 * @param signals the signals, in any order: {@link SignalRunner} orders them
 * @param notes what the detector could not look at, such as a file over a size cap or a search cut at a limit. Empty
 *     when it looked at everything it should
 */
public record Detection(List<Signal> signals, List<String> notes) {
    public Detection {
        signals = List.copyOf(signals);
        notes = List.copyOf(notes);
    }

    /** Signals found by looking at everything. */
    public static Detection of(List<Signal> signals) {
        return new Detection(signals, List.of());
    }
}
