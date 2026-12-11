package dev.joao.skeptic.analyse.internal.plan;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.impact.CrossCuttingReach;
import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.analyse.plan.RiskBreakdown;
import dev.joao.skeptic.analyse.plan.RiskWeights;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The risk formula of DESIGN §6.6 over a unit. */
public final class Risk {
    private Risk() {}

    /** The unit's risk, term by term. */
    public static RiskBreakdown of(Units.Draft unit, RiskWeights weights) {
        Set<SymbolId> own = unit.ids();
        Set<SymbolId> callers = new HashSet<>();
        Set<String> entryPoints = new HashSet<>();
        Map<SymbolId, Integer> crossCutting = new HashMap<>();
        for (SymbolImpact s : unit.symbols()) {
            for (CallSite c : s.callers().items()) {
                if (c.depth() == 1 && !own.contains(c.caller())) {
                    callers.add(c.caller());
                }
            }
            for (EntryPath p : s.entryPoints().items()) {
                entryPoints.add(key(p.entryPoint()));
            }
            s.crossCutting().map(CrossCuttingReach::marker).ifPresent(m -> crossCutting.put(m.symbol(), m.wraps()));
        }
        double reached = entryPoints.size()
                + crossCutting.values().stream().mapToInt(Integer::intValue).sum();
        double signals = unit.signals().stream().mapToDouble(Signal::weight).sum();
        boolean discounted = unit.layer().testOnly() || unit.layer().docsOnly();
        return new RiskBreakdown(
                unit.layer().weight(),
                Math.log1p(callers.size()),
                reached,
                signals,
                !discounted && untested(unit.symbols()) ? weights.noTest() : 0,
                discounted ? weights.testOrDocsOnly() : 0);
    }

    /**
     * True when the unit has changed methods or constructors at the head and complete searches found no test reaching
     * any of them. A search that could not tell never counts as untested.
     */
    private static boolean untested(List<SymbolImpact> symbols) {
        List<SymbolImpact> code = symbols.stream()
                .filter(s -> !s.symbol().kinds().contains(ChangeKind.REMOVED))
                .filter(s ->
                        s.symbol().kind() == SymbolKind.METHOD || s.symbol().kind() == SymbolKind.CONSTRUCTOR)
                .toList();
        return !code.isEmpty() && code.stream().allMatch(SymbolImpact::knownUntested);
    }

    /** An entry point told apart by its symbol, kind and name. */
    static String key(EntryPointFact e) {
        return e.symbol().value() + "|" + e.kind() + "|" + e.displayName();
    }
}
