package dev.joao.skeptic.analyse.plan;

import dev.joao.skeptic.analyse.internal.plan.TierFacts;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.facts.FactProvider;
import java.util.List;
import java.util.Optional;

/**
 * The tier 3 and tier 4 fact providers of DESIGN §6.7, measured from a built plan, for {@link
 * dev.joao.skeptic.analyse.facts.FactsBuilder} after the tier 1 providers. Every fact is measured from the index at
 * the head (source {@code INDEX}), and a side the index could not answer for gives a fact saying so.
 *
 * <ul>
 *   <li>Tier 3: {@code NEW_COMPILE_ERROR} (errors at the head that the merge-base does not have, matched by file,
 *       through renames, and message, so moved lines don't count), {@code CHANGED_SYMBOL} (with direct callers
 *       counts), {@code TEST_REACH} and {@code UNTESTED_SYMBOL}.
 *   <li>Tier 4: {@code CHANGE_KIND}, {@code ENTRY_POINT_REACHED} (with the cross-cutting markers), {@code GRAPH_DIFF}
 *       and {@code RISK}.
 * </ul>
 */
public final class PlanFacts {
    private PlanFacts() {}

    /**
     * The providers, in the order their facts are numbered.
     *
     * @param report the built plan
     * @param facts the index, whose {@link CodeFacts#compileErrors()} answers when it holds compile errors
     * @param compileErrors the compile errors to read when the index's facts hold none
     */
    public static List<FactProvider> providers(
            PlanReport report, CodeFacts facts, Optional<CompileErrorSource> compileErrors) {
        return List.of(
                context -> TierFacts.newCompileErrors(report, facts, compileErrors),
                context -> TierFacts.changedSymbols(report),
                context -> TierFacts.testReach(report),
                context -> TierFacts.changeKinds(report),
                context -> TierFacts.entryPoints(report),
                context -> TierFacts.graphDiff(report),
                context -> TierFacts.risk(report));
    }
}
