package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.annotation.PlanAnnotations.StoredPlan;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AnnotationWiringTest {

    static final PrNumber PR = PrNumber.of(3);
    static final CommitSha OLD = CommitSha.of("1".repeat(40));
    static final CommitSha NEW = CommitSha.of("2".repeat(40));
    static final CommitSha OTHER = CommitSha.of("3".repeat(40));
    static final CommitSha BASE = CommitSha.of("4".repeat(40));

    private final TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA);
    private final StoredPlans plans = StoredPlans.sqlite(db.dataSource());

    @AfterEach
    void close() {
        db.close();
    }

    private void store(CommitSha head, Instant at, String bundle) {
        ReviewUnit unit = new ReviewUnit("U1", 1, 1.0, "u", List.of(), List.of(), List.of(), bundle);
        plans.save(new AnalysedPlan(
                new Plan(PR, head, List.of(unit), List.of(), List.of()),
                BASE,
                IndexAvailability.READY,
                IndexAvailability.READY,
                JobId.of("01JF00000000000000000000J1"),
                at,
                Set.of()));
    }

    @Test
    void thePlanOfTheHeadIsReadElseThePrsNewest() {
        store(OLD, Instant.parse("2026-12-10T10:00:00Z"), "{}");
        store(NEW, Instant.parse("2026-12-11T10:00:00Z"), "{}");

        Optional<StoredPlan> old = AnnotationWiring.storedPlan(plans, PR, OLD);
        assertThat(old.orElseThrow().plan().head()).isEqualTo(OLD);
        assertThat(old.orElseThrow().mergeBase()).isEqualTo(BASE);
        assertThat(old.orElseThrow().job()).contains(JobId.of("01JF00000000000000000000J1"));
        assertThat(old.orElseThrow().analysedAt()).isEqualTo(Instant.parse("2026-12-10T10:00:00Z"));
        assertThat(AnnotationWiring.storedPlan(plans, PR, OTHER)
                        .orElseThrow()
                        .plan()
                        .head())
                .as("a head without a plan reads the newest")
                .isEqualTo(NEW);
        assertThat(AnnotationWiring.storedPlan(plans, PrNumber.of(4), OTHER)).isEmpty();
    }

    @Test
    void renamesAreTheBundlesChangedSignaturesOfTheHeadsOwnPlan() {
        store(NEW, Instant.parse("2026-12-11T10:00:00Z"), """
                {"symbols": [
                  {"id": "a.A#run(int)", "baseId": "a.A#run()", "headId": "a.A#run(int)"},
                  {"id": "a.A#same()", "baseId": "a.A#same()", "headId": "a.A#same()"},
                  {"id": "a.A#added()", "headId": "a.A#added()"},
                  {"id": "x", "baseId": "", "headId": "a.A#bad()"}
                ]}
                """);

        assertThat(AnnotationWiring.renames(plans, PR, NEW))
                .isEqualTo(Map.of(SymbolId.of("a.A#run()"), SymbolId.of("a.A#run(int)")));
        assertThat(AnnotationWiring.renames(plans, PR, OTHER))
                .as("only the head's own plan")
                .isEmpty();
    }

    @Test
    void aBundleThatIsNotJsonRenamesNothing() {
        store(NEW, Instant.parse("2026-12-11T10:00:00Z"), "not json");

        assertThat(AnnotationWiring.renames(plans, PR, NEW)).isEmpty();
    }
}
