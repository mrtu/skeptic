package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.analyse.signals.SignalRules;
import dev.joao.skeptic.core.model.SymbolId;

/**
 * {@code query-in-loop}: a call to a DAO or a query API (JDBI, JDBC: the rules' {@code daoTypeNames},
 * {@code daoPackages} and {@code queryTypes}) inside a loop of a changed method. A heuristic (see
 * {@link LoopCallDetector}). Needs the head's index.
 */
public final class QueryInLoopDetector extends LoopCallDetector {
    @Override
    public String kind() {
        return SignalKinds.QUERY_IN_LOOP;
    }

    @Override
    boolean isTarget(SignalRules rules, SymbolId target) {
        return rules.isQuery(target);
    }

    @Override
    String what() {
        return "query";
    }
}
