package dev.joao.skeptic.core.annotation;

import static dev.joao.skeptic.core.annotation.AnnotationFixtures.DAO;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.HEAD;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.SAVE;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.SERVICE;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.lines;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.symbol;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.annotation.AnnotationStatus.Tone;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The small value types around {@link Annotation}. */
class AnnotationValuesTest {

    @Test
    void aPlacedRefHasAtAndAnUnplacedOneAReason() {
        for (ResolvedRef.State state : ResolvedRef.State.values()) {
            boolean placed = state != ResolvedRef.State.LOST && state != ResolvedRef.State.UNRESOLVED;
            if (placed) {
                assertThat(ResolvedRef.placed(state, lines(SERVICE, 1, 1), true).inDiff())
                        .isTrue();
                assertThatThrownBy(() -> ResolvedRef.unplaced(state, "why"))
                        .as(state.name())
                        .isInstanceOf(IllegalArgumentException.class);
            } else {
                assertThat(ResolvedRef.unplaced(state, "the index is not ready").reason())
                        .contains("the index is not ready");
                assertThatThrownBy(() -> ResolvedRef.placed(state, lines(SERVICE, 1, 1), false))
                        .as(state.name())
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> new ResolvedRef(state, Optional.empty(), false, Optional.empty()))
                        .as(state.name())
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> new ResolvedRef(state, Optional.empty(), true, Optional.of("x")))
                        .as(state.name())
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(new ResolvedRef(
                        ResolvedRef.State.MOVED,
                        Optional.of(lines(SERVICE, 2, 2)),
                        false,
                        Optional.of("moved from :1")))
                .isNotNull();
    }

    @Test
    void aReasonIsBounded() {
        assertThat(ResolvedRef.unplaced(ResolvedRef.State.LOST, "x".repeat(ResolvedRef.REASON_MAX)))
                .isNotNull();
        assertThatThrownBy(() -> ResolvedRef.unplaced(ResolvedRef.State.LOST, "x".repeat(ResolvedRef.REASON_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ResolvedRef.unplaced(ResolvedRef.State.LOST, " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTargetStartsUnresolved() {
        AnnotationTarget t = AnnotationTarget.of(symbol(SAVE), AnnotationTarget.Role.STEP);
        assertThat(t.resolved()).isEmpty();
        ResolvedRef r = ResolvedRef.unplaced(ResolvedRef.State.UNRESOLVED, "no declaration");
        assertThat(t.withResolved(r))
                .isEqualTo(new AnnotationTarget(symbol(SAVE), AnnotationTarget.Role.STEP, Optional.of(r)));
    }

    @Test
    void statusStatesArePrintableAsciiAndTonesHaveLowerCaseWireNames() {
        assertThat(AnnotationStatus.of("OPEN", Tone.DANGER).state()).isEqualTo("OPEN");
        assertThat(AnnotationStatus.of("not relevant", Tone.DONE).tone()).isEqualTo(Tone.DONE);
        assertThat(AnnotationStatus.of("x".repeat(AnnotationStatus.STATE_MAX), Tone.NEUTRAL))
                .isNotNull();
        for (String bad : List.of("", " open", "open ", "x".repeat(AnnotationStatus.STATE_MAX + 1), "a\nb", "é")) {
            assertThatThrownBy(() -> AnnotationStatus.of(bad, Tone.ACCENT))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(Tone.ATTENTION.wire()).isEqualTo("attention");
        assertThat(List.of(Tone.values()).stream().map(Tone::wire))
                .containsExactly("danger", "attention", "accent", "neutral", "done");
    }

    @Test
    void ownersAreTokens() {
        assertThat(AnnotationOwner.of("finding", "01JF000000000000000000000A").kind())
                .isEqualTo("finding");
        assertThat(AnnotationOwner.of("overlay-note", "x".repeat(AnnotationOwner.ID_MAX)))
                .isNotNull();
        assertThatThrownBy(() -> AnnotationOwner.of("Finding", "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnnotationOwner.of("finding", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnnotationOwner.of("finding", "a b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnnotationOwner.of("finding", "x".repeat(AnnotationOwner.ID_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void provenanceBoundsWho() {
        AnnotationProvenance plain = AnnotationProvenance.at(HEAD, AnnotationFixtures.AT);
        assertThat(plain.job()).isEmpty();
        assertThat(plain.outOfDate()).isEmpty();
        AnnotationProvenance full = new AnnotationProvenance(
                Optional.of(JobId.of("01JF000000000000000000000A")),
                HEAD,
                AnnotationFixtures.AT,
                Optional.of("octocat"),
                Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED));
        assertThat(full.by()).contains("octocat");
        assertThat(new AnnotationProvenance(
                        Optional.empty(), HEAD, AnnotationFixtures.AT, Optional.of("x".repeat(100)), Optional.empty()))
                .isNotNull();
        assertThatThrownBy(() -> new AnnotationProvenance(
                        Optional.empty(), HEAD, AnnotationFixtures.AT, Optional.of("x".repeat(101)), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationProvenance(
                        Optional.empty(), HEAD, AnnotationFixtures.AT, Optional.of(""), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void dataRecordsCheckTheirFields() {
        assertThatThrownBy(() -> new AnnotationData.GithubThread(false, false, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.FlowStep(0, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.StageNote("S1", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.StoryNode("S1", -1, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AnnotationData.StoryNode("S1", 0, Optional.empty()).index())
                .isZero();
        assertThatThrownBy(() -> new AnnotationData.Signal("a b", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.Signal("s", Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.OverlayNote("", "k", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.OverlayFlag("m", "x".repeat(AnnotationData.TOKEN_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new AnnotationData.OverlayFlag("m", "x".repeat(AnnotationData.TOKEN_MAX)))
                .isNotNull();
        assertThatThrownBy(() -> new AnnotationData.ProposalEvidence("p", "‮"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.ImpactedPoint("S1", List.of("body", "")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AnnotationData.ImpactedPoint("S1", java.util.Collections.nCopies(11, "body")))
                .isInstanceOf(IllegalArgumentException.class);
        List<String> kinds = new ArrayList<>(List.of("body"));
        AnnotationData.ImpactedPoint point = new AnnotationData.ImpactedPoint("S1", kinds);
        kinds.add("signature");
        assertThat(point.changeKinds()).containsExactly("body");
        for (Annotation a : AnnotationFixtures.everyKind()) {
            assertThat(a.data().kind()).isEqualTo(a.kind());
        }
    }

    @Test
    void aBatchSaysWhyWhenNotOkAndHasItemsOnlyWhenOk() {
        List<Annotation> all = AnnotationFixtures.everyKind();
        assertThat(AnnotationBatch.ok(all).items()).isEqualTo(all);
        assertThat(AnnotationBatch.ok(List.of()).items()).isEmpty();
        for (AnnotationBatch.State state : AnnotationBatch.State.values()) {
            if (state == AnnotationBatch.State.OK) {
                continue;
            }
            assertThat(AnnotationBatch.empty(state, "why").detail()).contains("why");
            assertThatThrownBy(() -> new AnnotationBatch(state, Optional.empty(), List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new AnnotationBatch(state, Optional.of("why"), all))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> AnnotationBatch.empty(AnnotationBatch.State.FAILED, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() ->
                        AnnotationBatch.empty(AnnotationBatch.State.FAILED, "x".repeat(AnnotationBatch.DETAIL_MAX + 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnnotationBatch.ok(List.of(all.getFirst(), all.getFirst())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate");
    }

    @Test
    void queryFilters() {
        AnnotationQuery all = AnnotationQuery.all(PrNumber.of(1), HEAD, AnnotationFixtures.BASE);
        List<Annotation> every = AnnotationFixtures.everyKind();
        assertThat(every).allMatch(all::wants);

        AnnotationQuery hints = all.withKinds(Set.of(AnnotationKind.HINT));
        assertThat(every.stream().filter(hints::wants))
                .extracting(Annotation::kind)
                .containsExactly(AnnotationKind.HINT);

        AnnotationQuery overlay = all.withSources(Set.of(AnnotationSource.OVERLAY));
        assertThat(every.stream().filter(overlay::wants))
                .extracting(Annotation::kind)
                .containsExactly(AnnotationKind.OVERLAY_NOTE, AnnotationKind.OVERLAY_FLAG);

        AnnotationQuery both = all.withKinds(Set.of(AnnotationKind.HINT)).withSources(Set.of(AnnotationSource.OVERLAY));
        assertThat(every.stream().filter(both::wants)).isEmpty();

        // On the DAO: the finding (related anchor), the thread and the evidence, plus every symbol-only annotation
        AnnotationQuery dao = all.withPaths(Set.of(DAO));
        assertThat(every.stream().filter(dao::wants))
                .extracting(Annotation::kind)
                .containsExactly(
                        AnnotationKind.FINDING,
                        AnnotationKind.GITHUB_THREAD,
                        AnnotationKind.GRAPH_NOTE,
                        AnnotationKind.FLOW_STEP,
                        AnnotationKind.IMPACTED_POINT,
                        AnnotationKind.STORY_NODE,
                        AnnotationKind.STAGE_NOTE,
                        AnnotationKind.OVERLAY_NOTE,
                        AnnotationKind.OVERLAY_FLAG,
                        AnnotationKind.PROPOSAL_EVIDENCE);
        AnnotationQuery nowhere = all.withPaths(Set.of(RepoPath.of("x.txt")));
        assertThat(every.stream().filter(nowhere::wants))
                .allMatch(a -> a.targets().stream().anyMatch(t -> t.ref().path().isEmpty()));
        assertThat(all.withPaths(Set.of(DAO)).withKinds(Set.of()).paths()).containsExactly(DAO);
    }

    @Test
    void queryCopiesItsSets() {
        Set<AnnotationKind> kinds = new java.util.HashSet<>(Set.of(AnnotationKind.HINT));
        AnnotationQuery q =
                new AnnotationQuery(PrNumber.of(1), HEAD, AnnotationFixtures.BASE, kinds, Set.of(), Set.of());
        kinds.add(AnnotationKind.FINDING);
        assertThat(q.kinds()).containsExactly(AnnotationKind.HINT);
    }
}
