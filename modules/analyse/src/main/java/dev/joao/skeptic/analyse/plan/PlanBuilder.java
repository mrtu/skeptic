package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.analyse.internal.plan.Bundles;
import dev.joao.skeptic.analyse.internal.plan.Risk;
import dev.joao.skeptic.analyse.internal.plan.Stories;
import dev.joao.skeptic.analyse.internal.plan.Units;
import dev.joao.skeptic.analyse.internal.signals.Quote;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Builds a PR head's review plan (DESIGN §6.6) from the earlier stages, deterministically and with no index reads: the
 * impact holds every graph answer the plan needs.
 *
 * <ul>
 *   <li><b>Units</b>: one per changed member, a member joining another's unit when that changed member of its type is
 *       its only direct caller or the only method it calls; one per type added or removed whole; one per layer for
 *       the changed files that hold no changed symbol.
 *   <li><b>Signals</b>: each goes to the unit holding its symbol, else the one whose declaration holds its line, else
 *       the first holding its file. The rest are PR-wide.
 *   <li><b>Risk</b>: {@link RiskBreakdown}, units ordered by risk, highest first, ties broken by path, then symbol id.
 *       Units are numbered {@code U1}, {@code U2} in that order.
 *   <li><b>Bundles</b>: the {@code unit} MCP output, at most 64 KiB each.
 *   <li><b>Stories</b> for Explain mode, from the impact and the units.
 *   <li>The user's pending decisions from the findings, verifier verdicts empty until Phase 5, no Bazel results.
 * </ul>
 */
public final class PlanBuilder {
    /** The longest finding title a pending decision quotes, in code points. */
    static final int DECISION_TITLE = 200;

    private final RiskWeights weights;

    /** A builder with the default risk weights. */
    public PlanBuilder() {
        this(RiskWeights.defaults());
    }

    public PlanBuilder(RiskWeights weights) {
        this.weights = weights;
    }

    /** The plan and what it was built from. */
    public PlanReport build(PlanInput input) {
        Units.Grouping grouping =
                Units.group(input.changes(), input.impact(), input.signals().signals());
        record Scored(Units.Draft draft, RiskBreakdown risk) {}
        List<Scored> scored = new ArrayList<>();
        for (Units.Draft d : grouping.units()) {
            scored.add(new Scored(d, Risk.of(d, weights)));
        }
        scored.sort(Comparator.comparingDouble((Scored s) -> s.risk().total())
                .reversed()
                .thenComparing(s -> s.draft().paths().isEmpty()
                        ? ""
                        : s.draft().paths().getFirst().value())
                .thenComparing(s -> s.draft().symbols().isEmpty()
                        ? ""
                        : s.draft().symbols().getFirst().id().value()));

        Bundles.Context context = new Bundles.Context(input.changes(), input.diff(), input.git());
        List<PlannedUnit> planned = new ArrayList<>();
        List<Stories.Unit> storyUnits = new ArrayList<>();
        for (int i = 0; i < scored.size(); i++) {
            Units.Draft d = scored.get(i).draft();
            RiskBreakdown risk = scored.get(i).risk();
            String id = "U" + (i + 1);
            List<SymbolId> symbols = d.symbols().stream().map(SymbolImpact::id).toList();
            ReviewUnit unit = new ReviewUnit(
                    id,
                    i + 1,
                    risk.total(),
                    d.title(),
                    symbols,
                    d.paths(),
                    d.signals(),
                    Bundles.of(id, d, risk, context));
            planned.add(new PlannedUnit(unit, d.kind(), d.layer(), d.symbols(), d.files(), risk));
            storyUnits.add(new Stories.Unit(id, risk.total(), d.kind(), d));
        }

        Plan plan = new Plan(
                input.scope().pr(),
                input.scope().head(),
                planned.stream().map(PlannedUnit::unit).toList(),
                grouping.prWide(),
                pendingDecisions(input),
                Stories.of(storyUnits, input.impact(), input.overlayFlows()),
                List.of());
        return new PlanReport(plan, planned, input.changes(), input.impact());
    }

    /** The open findings the user has not decided, by file id, each with its severity and quoted title. */
    private static List<String> pendingDecisions(PlanInput input) {
        Map<FindingFileId, FindingView> pending =
                input.findings().pendingDecisions(input.scope().pr());
        return pending.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.comparing(FindingFileId::toString)))
                .map(e -> e.getKey() + " " + e.getValue().severity() + ": "
                        + Quote.of(e.getValue().title(), DECISION_TITLE))
                .toList();
    }
}
