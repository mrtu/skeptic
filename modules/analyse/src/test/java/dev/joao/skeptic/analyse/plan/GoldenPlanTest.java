package dev.joao.skeptic.analyse.plan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.impact.PrFixture;
import dev.joao.skeptic.analyse.signals.SignalReport;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.Signal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The golden plan of the fixture PR ({@link SavePerOrgPr}): units, risk order, bundles and stories. Regenerate with
 * {@code UPDATE_GOLDENS=true} and read the diff.
 */
class GoldenPlanTest {
    @Test
    void thePlanMatchesItsGolden() throws Exception {
        Goldens.check("save-per-org-plan.json", Goldens.json(SavePerOrgPr.plan().plan()));
    }

    @Test
    void theRiskOrderMatchesItsGolden() throws Exception {
        Goldens.check("save-per-org-risk.txt", Goldens.risk(SavePerOrgPr.plan()));
    }

    @Test
    void theStoriesMatchTheirGolden() throws Exception {
        Goldens.check(
                "save-per-org-stories.txt", Goldens.stories(SavePerOrgPr.plan().plan()));
    }

    @Test
    void thePlanIsTheSameWhateverTheSignalOrder() {
        PrFixture pr = SavePerOrgPr.pr();
        PlanInput input = SavePerOrgPr.input(pr);
        List<Signal> reversed = new ArrayList<>(input.signals().signals());
        Collections.reverse(reversed);
        PlanInput shuffled = new PlanInput(
                input.scope(),
                input.diff(),
                input.changes(),
                input.impact(),
                new SignalReport(reversed, List.of()),
                input.git(),
                input.findings());

        Plan a = new PlanBuilder().build(input).plan();
        Plan b = new PlanBuilder().build(shuffled).plan();

        assertThat(a.units().stream().map(u -> u.title()).toList())
                .isEqualTo(b.units().stream().map(u -> u.title()).toList());
        assertThat(Goldens.stories(a)).isEqualTo(Goldens.stories(b));
        assertThat(Goldens.json(new PlanBuilder().build(input).plan())).isEqualTo(Goldens.json(a));
    }
}
