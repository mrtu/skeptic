package dev.joao.skeptic.core.annotation;

import static dev.joao.skeptic.core.annotation.AnnotationKinds.Display.OFF;
import static dev.joao.skeptic.core.annotation.AnnotationKinds.Display.ON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.annotation.AnnotationKinds.Badge;
import dev.joao.skeptic.core.annotation.AnnotationKinds.Spec;
import dev.joao.skeptic.core.annotation.AnnotationKinds.Surface;
import dev.joao.skeptic.core.model.CodeRef.Anchoring;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The registry against §3.2's table. */
class AnnotationKindsTest {

    @Test
    void everyKindHasASpecAndAUniqueKey() {
        assertThat(AnnotationKinds.all()).extracting(Spec::kind).containsExactly(AnnotationKind.values());
        for (AnnotationKind kind : AnnotationKind.values()) {
            assertThat(AnnotationKinds.spec(kind).kind()).isEqualTo(kind);
            assertThat(AnnotationKind.ofKey(kind.key())).contains(kind);
            assertThat(kind.key()).matches("[a-z]+(-[a-z]+)*");
        }
        assertThat(Arrays.stream(AnnotationKind.values())
                        .map(AnnotationKind::key)
                        .distinct())
                .hasSize(AnnotationKind.values().length);
        assertThat(AnnotationKind.ofKey("FINDING")).isEmpty();
        assertThat(AnnotationKind.ofKey("draft-comment")).isEmpty();
    }

    @Test
    void theWireKeysAreTheDesignNotes() {
        assertThat(Arrays.stream(AnnotationKind.values()).map(AnnotationKind::key))
                .containsExactly(
                        "finding",
                        "hint",
                        "github-thread",
                        "graph-note",
                        "flow-step",
                        "impacted-point",
                        "story-node",
                        "stage-note",
                        "signal",
                        "overlay-note",
                        "overlay-flag",
                        "proposal-evidence");
    }

    @Test
    void sourcesFollowTheTable() {
        assertThat(sources(AnnotationKind.FINDING))
                .containsExactlyInAnyOrder(AnnotationSource.AGENT, AnnotationSource.USER);
        assertThat(sources(AnnotationKind.HINT)).containsExactly(AnnotationSource.AGENT);
        assertThat(sources(AnnotationKind.GITHUB_THREAD)).containsExactly(AnnotationSource.GITHUB);
        assertThat(sources(AnnotationKind.GRAPH_NOTE))
                .containsExactlyInAnyOrder(AnnotationSource.AGENT, AnnotationSource.USER);
        assertThat(sources(AnnotationKind.FLOW_STEP)).containsExactly(AnnotationSource.AGENT);
        assertThat(sources(AnnotationKind.IMPACTED_POINT)).containsExactly(AnnotationSource.ANALYSIS);
        assertThat(sources(AnnotationKind.STORY_NODE))
                .containsExactlyInAnyOrder(AnnotationSource.ANALYSIS, AnnotationSource.OVERLAY);
        assertThat(sources(AnnotationKind.STAGE_NOTE)).containsExactly(AnnotationSource.AGENT);
        assertThat(sources(AnnotationKind.SIGNAL)).containsExactly(AnnotationSource.ANALYSIS);
        assertThat(sources(AnnotationKind.OVERLAY_NOTE)).containsExactly(AnnotationSource.OVERLAY);
        assertThat(sources(AnnotationKind.OVERLAY_FLAG)).containsExactly(AnnotationSource.OVERLAY);
        assertThat(sources(AnnotationKind.PROPOSAL_EVIDENCE)).containsExactly(AnnotationSource.AGENT);
    }

    @Test
    void anchoringsFollowTheTable() {
        assertThat(anchorings(AnnotationKind.FINDING)).containsExactly(Anchoring.LINES);
        assertThat(anchorings(AnnotationKind.HINT)).containsExactly(Anchoring.LINES);
        assertThat(anchorings(AnnotationKind.GITHUB_THREAD)).containsExactly(Anchoring.LINES);
        assertThat(anchorings(AnnotationKind.GRAPH_NOTE)).containsExactlyInAnyOrder(Anchoring.SYMBOL, Anchoring.EDGE);
        assertThat(anchorings(AnnotationKind.FLOW_STEP)).containsExactlyInAnyOrder(Anchoring.LINES, Anchoring.SYMBOL);
        assertThat(anchorings(AnnotationKind.IMPACTED_POINT))
                .containsExactlyInAnyOrder(Anchoring.SYMBOL, Anchoring.EDGE);
        assertThat(anchorings(AnnotationKind.STORY_NODE)).containsExactlyInAnyOrder(Anchoring.SYMBOL, Anchoring.EDGE);
        assertThat(anchorings(AnnotationKind.STAGE_NOTE)).containsExactlyInAnyOrder(Anchoring.SYMBOL, Anchoring.EDGE);
        assertThat(anchorings(AnnotationKind.SIGNAL))
                .containsExactlyInAnyOrder(Anchoring.FILE, Anchoring.LINES, Anchoring.SYMBOL);
        assertThat(anchorings(AnnotationKind.OVERLAY_NOTE)).containsExactly(Anchoring.SYMBOL);
        assertThat(anchorings(AnnotationKind.OVERLAY_FLAG)).containsExactly(Anchoring.SYMBOL);
        assertThat(anchorings(AnnotationKind.PROPOSAL_EVIDENCE)).containsExactly(Anchoring.LINES);
    }

    @Test
    void surfacesFollowTheTable() {
        Map<Surface, AnnotationKinds.Display> all = Map.of(
                Surface.DIFF_ZONE, ON,
                Surface.GUTTER, ON,
                Surface.TREE_BADGE, ON,
                Surface.FLOW_CHIP, ON,
                Surface.LIST_ROW, ON,
                Surface.TIMELINE, ON);
        assertThat(surfaces(AnnotationKind.FINDING)).isEqualTo(all);
        assertThat(surfaces(AnnotationKind.GRAPH_NOTE)).isEqualTo(all);
        assertThat(surfaces(AnnotationKind.HINT))
                .doesNotContainKey(Surface.TIMELINE)
                .containsEntry(Surface.DIFF_ZONE, ON);
        assertThat(surfaces(AnnotationKind.GITHUB_THREAD)).doesNotContainKey(Surface.FLOW_CHIP);
        assertThat(surfaces(AnnotationKind.FLOW_STEP)).isEqualTo(Map.of(Surface.GUTTER, ON, Surface.FLOW_CHIP, ON));
        assertThat(surfaces(AnnotationKind.STORY_NODE)).isEqualTo(Map.of(Surface.FLOW_CHIP, ON, Surface.LIST_ROW, ON));
        assertThat(surfaces(AnnotationKind.STAGE_NOTE)).containsEntry(Surface.DIFF_ZONE, OFF);
        // Q7: signals and overlay notes are gutter marks off by default, zones only through the filter
        assertThat(surfaces(AnnotationKind.SIGNAL))
                .containsEntry(Surface.GUTTER, OFF)
                .doesNotContainKey(Surface.DIFF_ZONE);
        assertThat(surfaces(AnnotationKind.OVERLAY_NOTE))
                .containsEntry(Surface.GUTTER, OFF)
                .containsEntry(Surface.DIFF_ZONE, OFF)
                .containsEntry(Surface.LIST_ROW, ON);
        assertThat(surfaces(AnnotationKind.OVERLAY_FLAG)).containsEntry(Surface.DIFF_ZONE, ON);
        assertThat(surfaces(AnnotationKind.PROPOSAL_EVIDENCE)).isEqualTo(Map.of(Surface.GUTTER, OFF));
        assertThat(AnnotationKinds.spec(AnnotationKind.SIGNAL).shownByDefault(Surface.GUTTER))
                .isFalse();
        assertThat(AnnotationKinds.spec(AnnotationKind.SIGNAL).shownByDefault(Surface.LIST_ROW))
                .isTrue();
        assertThat(AnnotationKinds.spec(AnnotationKind.SIGNAL).shownByDefault(Surface.TIMELINE))
                .isFalse();
    }

    @Test
    void badgesFollowTheTable() {
        assertThat(AnnotationKinds.spec(AnnotationKind.FINDING).badge()).contains(Badge.COUNT);
        assertThat(AnnotationKinds.spec(AnnotationKind.GITHUB_THREAD).badge()).contains(Badge.COUNT);
        assertThat(AnnotationKinds.spec(AnnotationKind.HINT).badge()).contains(Badge.DOT);
        assertThat(AnnotationKinds.spec(AnnotationKind.GRAPH_NOTE).badge()).contains(Badge.DOT);
        assertThat(AnnotationKinds.spec(AnnotationKind.IMPACTED_POINT).badge()).contains(Badge.DOT);
        assertThat(AnnotationKinds.spec(AnnotationKind.OVERLAY_FLAG).badge()).contains(Badge.DOT);
        assertThat(AnnotationKinds.spec(AnnotationKind.STORY_NODE).badge()).isEmpty();
    }

    @Test
    void onlyFindingsAndEvidenceHaveManyTargets() {
        for (Spec spec : AnnotationKinds.all()) {
            boolean many = spec.kind() == AnnotationKind.FINDING || spec.kind() == AnnotationKind.PROPOSAL_EVIDENCE;
            assertThat(spec.maxTargets()).as(spec.kind().key()).isEqualTo(many ? Annotation.TARGETS_MAX : 1);
        }
    }

    @Test
    void aSpecHoldsItsOwnRules() {
        Set<AnnotationSource> agent = Set.of(AnnotationSource.AGENT);
        Set<Anchoring> lines = Set.of(Anchoring.LINES);
        Map<Surface, AnnotationKinds.Display> gutter = Map.of(Surface.GUTTER, ON);
        assertThat(new Spec(AnnotationKind.HINT, "Hint", agent, lines, 1, gutter, Optional.empty()))
                .isNotNull();
        assertThatThrownBy(() -> new Spec(AnnotationKind.HINT, " ", agent, lines, 1, gutter, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spec(AnnotationKind.HINT, "Hint", Set.of(), lines, 1, gutter, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spec(AnnotationKind.HINT, "Hint", agent, Set.of(), 1, gutter, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spec(AnnotationKind.HINT, "Hint", agent, lines, 0, gutter, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spec(AnnotationKind.HINT, "Hint", agent, lines, 21, gutter, Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spec(AnnotationKind.HINT, "Hint", agent, lines, 1, gutter, Optional.of(Badge.DOT)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Spec(
                        AnnotationKind.HINT, "Hint", agent, lines, 1, Map.of(Surface.TREE_BADGE, ON), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Set<AnnotationSource> sources(AnnotationKind kind) {
        return AnnotationKinds.spec(kind).sources();
    }

    private static Set<Anchoring> anchorings(AnnotationKind kind) {
        return AnnotationKinds.spec(kind).anchorings();
    }

    private static Map<Surface, AnnotationKinds.Display> surfaces(AnnotationKind kind) {
        return AnnotationKinds.spec(kind).surfaces();
    }
}
