package dev.joao.skeptic.analyse.signals;

import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Optional;

/**
 * The signals of a PR and how each detector's run went.
 *
 * @param signals every signal, ordered by path (signals without a path last), line (without a line first), kind,
 *     symbol and message
 * @param outcomes one per detector, ordered by kind
 */
public record SignalReport(List<Signal> signals, List<DetectorOutcome> outcomes) {
    public SignalReport {
        signals = List.copyOf(signals);
        outcomes = List.copyOf(outcomes);
    }

    /** The outcome of a kind's detector, absent when no detector of that kind ran. */
    public Optional<DetectorOutcome> outcome(String kind) {
        return outcomes.stream().filter(o -> o.kind().equals(kind)).findFirst();
    }

    /** The signals of one kind, in report order. */
    public List<Signal> ofKind(String kind) {
        return signals.stream().filter(s -> s.kind().equals(kind)).toList();
    }

    /** True when every detector looked at everything it should. */
    public boolean complete() {
        return outcomes.stream().allMatch(o -> o.status() == DetectorOutcome.Status.COMPLETE);
    }
}
