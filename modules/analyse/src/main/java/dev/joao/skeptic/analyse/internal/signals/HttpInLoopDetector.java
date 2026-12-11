package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.analyse.signals.SignalRules;
import dev.joao.skeptic.core.model.SymbolId;

/**
 * {@code http-in-loop}: a call to an HTTP client (the rules' {@code httpTypes} and {@code httpTypeNames}) inside a
 * loop of a changed method. A heuristic (see {@link LoopCallDetector}). Needs the head's index.
 */
public final class HttpInLoopDetector extends LoopCallDetector {
    @Override
    public String kind() {
        return SignalKinds.HTTP_IN_LOOP;
    }

    @Override
    boolean isTarget(SignalRules rules, SymbolId target) {
        return rules.isHttp(target);
    }

    @Override
    String what() {
        return "HTTP request";
    }
}
