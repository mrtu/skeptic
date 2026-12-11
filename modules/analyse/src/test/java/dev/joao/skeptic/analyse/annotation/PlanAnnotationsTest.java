package dev.joao.skeptic.analyse.annotation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.annotation.PlanAnnotations.StoredPlan;
import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class PlanAnnotationsTest {

    static final PrNumber PR = PrNumber.of(7);
    static final CommitSha HEAD = CommitSha.of("a".repeat(40));
    static final CommitSha NEWER = CommitSha.of("b".repeat(40));
    static final CommitSha BASE = CommitSha.of("c".repeat(40));
    static final Instant AT = Instant.parse("2026-12-11T08:00:00Z");
    static final JobId JOB = JobId.of("01JF00000000000000000000J1");
    static final RepoPath SERVICE = RepoPath.of("src/a/Service.java");
    static final SymbolId RUN = SymbolId.of("a.Service#run()");
    static final SymbolId SAVE = SymbolId.of("a.Dao#save()");
    static final SymbolId GONE = SymbolId.of("a.Dao#old()");

    static StoryNode node(
            int index,
            OptionalInt parent,
            Optional<SymbolId> symbol,
            boolean changed,
            List<String> kinds,
            boolean overlay) {
        return new StoryNode(
                index,
                parent,
                parent.isPresent() ? StoryNode.Kind.CALL : StoryNode.Kind.CROSS_CUTTING,
                symbol,
                symbol.map(SymbolId::simpleName).orElse(""),
                changed,
                kinds,
                Optional.empty(),
                parent.isPresent() ? Optional.of(EdgeProvenance.RESOLVED) : Optional.empty(),
                Optional.empty(),
                List.of(),
                OptionalInt.empty(),
                overlay);
    }

    static StoredPlan plan() {
        ReviewUnit unit = new ReviewUnit(
                "U1",
                1,
                2.0,
                "Service.run",
                List.of(RUN, SAVE, RUN),
                List.of(SERVICE),
                List.of(
                        new Signal(
                                "broad-catch",
                                Optional.of(RUN),
                                Optional.of(SERVICE),
                                OptionalInt.of(5),
                                "Catches all",
                                1),
                        new Signal("todo", Optional.empty(), Optional.of(SERVICE), OptionalInt.of(9), "A TODO", 0.5),
                        new Signal("nothing", Optional.empty(), Optional.empty(), OptionalInt.empty(), "nowhere", 0.1)),
                "{}");
        Story story = new Story(
                "S1",
                1,
                Story.Kind.CROSS_CUTTING,
                "Saving",
                Optional.empty(),
                Optional.empty(),
                StorySource.INDEX,
                List.of(RUN, SAVE),
                List.of("U1"),
                1.0,
                List.of(
                        node(0, OptionalInt.empty(), Optional.of(RUN), true, List.of("body"), false),
                        node(1, OptionalInt.of(0), Optional.of(SAVE), false, List.of(), true),
                        node(2, OptionalInt.of(0), Optional.empty(), false, List.of(), false),
                        node(3, OptionalInt.of(1), Optional.of(GONE), true, List.of("removed", "has space"), false)),
                List.of(SERVICE),
                true,
                List.of());
        Plan plan = new Plan(
                PR,
                HEAD,
                List.of(unit),
                List.of(new Signal(
                        "pr-wide", Optional.empty(), Optional.of(SERVICE), OptionalInt.empty(), "Big PR", 2)),
                List.of(),
                List.of(story),
                List.of());
        return new StoredPlan(plan, BASE, Optional.of(JOB), AT);
    }

    static PlanAnnotations provider() {
        return new PlanAnnotations((pr, head) -> pr.equals(PR) ? Optional.of(plan()) : Optional.empty());
    }

    static AnnotationQuery at(CommitSha head) {
        return AnnotationQuery.all(PR, head, BASE);
    }

    private static Annotation byId(List<Annotation> items, String id) {
        return items.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow(() -> new AssertionError(id));
    }

    @Test
    void signalsAreSymbolLinesOrFileRefsAtThePlanHead() {
        List<Annotation> items = provider().annotations(at(HEAD)).items();

        assertThat(items.stream().filter(a -> a.kind() == AnnotationKind.SIGNAL).map(Annotation::id))
                .as("a signal on nothing is left out")
                .containsExactly("signal:pr:1", "signal:U1:1", "signal:U1:2");
        assertThat(byId(items, "signal:pr:1").primary().ref()).isEqualTo(CodeRef.file(HEAD, Side.HEAD, SERVICE));
        CodeRef onSymbol = byId(items, "signal:U1:1").primary().ref();
        assertThat(onSymbol.anchoring()).isEqualTo(CodeRef.Anchoring.SYMBOL);
        assertThat(onSymbol.lines()).contains(LineRange.line(5));
        assertThat(byId(items, "signal:U1:2").primary().ref())
                .isEqualTo(CodeRef.lines(HEAD, Side.HEAD, SERVICE, LineRange.line(9)));
        Annotation signal = byId(items, "signal:U1:1");
        assertThat(signal.data()).isEqualTo(new AnnotationData.Signal("broad-catch", 1));
        assertThat(signal.title()).isEqualTo("Catches all");
        assertThat(signal.owner().id()).isEqualTo("7:U1");
        assertThat(signal.provenance())
                .isEqualTo(new AnnotationProvenance(Optional.of(JOB), HEAD, AT, Optional.empty(), Optional.empty()));
    }

    @Test
    void storyNodesAreEdgesFromTheirParentAndChangedOnesAreImpactedPoints() {
        List<Annotation> items = provider().annotations(at(HEAD)).items();

        assertThat(items.stream()
                        .filter(a -> a.kind() == AnnotationKind.STORY_NODE)
                        .map(Annotation::id))
                .as("a node without a symbol is left out")
                .containsExactly("story-node:S1:0", "story-node:S1:1", "story-node:S1:3");
        assertThat(byId(items, "story-node:S1:0").primary().ref()).isEqualTo(CodeRef.symbol(HEAD, Side.HEAD, RUN));
        Annotation save = byId(items, "story-node:S1:1");
        assertThat(save.primary().ref()).isEqualTo(CodeRef.edge(HEAD, Side.HEAD, RUN, SAVE));
        assertThat(save.source()).as("the overlay's flow added it").isEqualTo(AnnotationSource.OVERLAY);
        assertThat(save.data()).isEqualTo(new AnnotationData.StoryNode("S1", 1, Optional.of(EdgeProvenance.RESOLVED)));
        assertThat(save.status().state()).isEqualTo("unchanged");

        assertThat(items.stream()
                        .filter(a -> a.kind() == AnnotationKind.IMPACTED_POINT)
                        .map(Annotation::id))
                .containsExactly("impacted-point:S1:0", "impacted-point:S1:3");
        Annotation removed = byId(items, "impacted-point:S1:3");
        assertThat(removed.primary().ref())
                .as("a removed symbol is at the merge-base")
                .isEqualTo(CodeRef.edge(BASE, Side.BASE, SAVE, GONE));
        assertThat(removed.data())
                .as("change kinds that are no tokens are dropped")
                .isEqualTo(new AnnotationData.ImpactedPoint("S1", List.of("removed")));
        assertThat(removed.title()).isEqualTo("Dao#old changed");
    }

    @Test
    void anOlderHeadsPlanIsServedOutOfDate() {
        List<Annotation> items = provider().annotations(at(NEWER)).items();

        assertThat(items).isNotEmpty().allSatisfy(a -> {
            assertThat(a.provenance().commit()).isEqualTo(HEAD);
            assertThat(a.provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
        });
    }

    @Test
    void noPlanIsNotRunNeverAnEmptyList() {
        AnnotationBatch batch = new PlanAnnotations((pr, head) -> Optional.empty()).annotations(at(HEAD));

        assertThat(batch.state()).isEqualTo(AnnotationBatch.State.NOT_RUN);
        assertThat(batch.detail()).isPresent();
    }

    @Test
    void theVersionFollowsThePlanAndTheChangedSymbolsAreTheUnitsWithoutRepeats() {
        assertThat(provider().version(PR, HEAD)).isEqualTo(HEAD.hex() + "@" + AT);
        assertThat(provider().version(PrNumber.of(8), HEAD)).isEqualTo("none");
        assertThat(PlanAnnotations.changedSymbols(Optional.of(plan()))).contains(List.of(RUN, SAVE));
        assertThat(PlanAnnotations.changedSymbols(Optional.empty())).isEmpty();
    }
}
