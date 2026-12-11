package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.analyse.impact.ImpactAnalyser;
import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.analyse.signals.SignalReport;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/** Plans of small PRs for tests. */
final class Plans {
    private Plans() {}

    static PlanReport build(PrFixture pr, List<Signal> signals) {
        return build(pr, signals, RiskWeights.defaults(), List.of());
    }

    static PlanReport build(PrFixture pr, List<Signal> signals, RiskWeights weights, List<OverlayFlow> flows) {
        return new PlanBuilder(weights)
                .build(new PlanInput(
                        pr.scope(),
                        pr.diff(),
                        pr.changes(),
                        new ImpactAnalyser().analyse(pr.changes(), pr.facts, pr.intel, Optional.empty()),
                        new SignalReport(signals, List.of()),
                        pr.git,
                        new SavePerOrgPr.StubFindings(Map.of()),
                        flows));
    }

    static PlanReport build(PrFixture pr) {
        return build(pr, List.of());
    }

    /** The unit holding a symbol. */
    static PlannedUnit unitOf(PlanReport report, String symbol) {
        return report.units().stream()
                .filter(u -> u.unit().symbols().contains(SymbolId.of(symbol)))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no unit holds " + symbol));
    }

    static Signal signal(String kind, Optional<String> symbol, Optional<String> path, OptionalInt line, double weight) {
        return new Signal(kind, symbol.map(SymbolId::of), path.map(RepoPath::of), line, kind + " here", weight);
    }
}
