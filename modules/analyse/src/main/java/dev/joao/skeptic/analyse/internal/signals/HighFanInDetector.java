package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.SymbolFact;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code high-fan-in}: a changed method or constructor with more direct callers at the head than the rules'
 * {@code highFanInCallers}, counting each calling method once, dispatch included. At most {@link #MAX_SYMBOLS} changed
 * members are asked about. Needs the head's index.
 */
public final class HighFanInDetector implements SignalDetector {
    /** The most changed members whose callers one run asks for. */
    static final int MAX_SYMBOLS = 300;

    @Override
    public String kind() {
        return SignalKinds.HIGH_FAN_IN;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.HEAD;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        List<SymbolFact> members = new Members(context).changedCallables(notes);
        if (members.size() > MAX_SYMBOLS) {
            notes.add("callers counted for the first " + MAX_SYMBOLS + " of " + members.size() + " changed members");
        }
        int threshold = context.rules().highFanInCallers();
        for (SymbolFact member : members.stream().limit(MAX_SYMBOLS).toList()) {
            CallerResult result =
                    context.head().intel().searchCallers(context.head().commit(), member.id(), 1);
            long callers = result.sites().stream()
                    .filter(s -> s.depth() == 1)
                    .map(CallSite::caller)
                    .distinct()
                    .count();
            if (callers <= threshold) {
                continue;
            }
            notes.add(context.signal(
                    kind(),
                    Optional.of(member.id()),
                    Optional.of(member.location().path()),
                    OptionalInt.of(member.namePosition().line()),
                    Quote.of(member.id().simpleName()) + " has " + (result.truncated() ? "at least " : "") + callers
                            + " direct callers: check that the change suits every one of them"));
        }
        return notes.detection();
    }
}
