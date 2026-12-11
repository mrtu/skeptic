package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.core.plan.Plan;
import java.util.List;

/**
 * A built plan with what it was built from, for the tier 3 and 4 facts ({@link PlanFacts}).
 *
 * @param plan the plan WF-5 stores and serves
 * @param units the plan's units with their members and risk terms, in plan order
 * @param changes the change set the plan was built from
 * @param impact the impact the plan was built from
 */
public record PlanReport(Plan plan, List<PlannedUnit> units, ChangeSet changes, ImpactReport impact) {
    public PlanReport {
        units = List.copyOf(units);
    }
}
