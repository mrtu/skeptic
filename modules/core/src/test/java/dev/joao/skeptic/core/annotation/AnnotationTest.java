package dev.joao.skeptic.core.annotation;

import static dev.joao.skeptic.core.annotation.AnnotationFixtures.DAO;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.HEAD;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.SAVE;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.SERVICE;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.annotation;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.edge;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.lines;
import static dev.joao.skeptic.core.annotation.AnnotationFixtures.symbol;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AnnotationTest {
    private static final AnnotationData FINDING = new AnnotationData.Finding(Severity.BLOCKER, Optional.empty());

    private static Annotation with(String id, String title, Optional<String> excerpt) {
        Annotation a = AnnotationFixtures.everyKind().getFirst();
        return new Annotation(
                id, a.kind(), a.source(), a.targets(), title, excerpt, a.status(), a.data(), a.provenance(), a.owner());
    }

    @Test
    void everyKindHasAValidFixture() {
        List<Annotation> all = AnnotationFixtures.everyKind();
        assertThat(all).extracting(Annotation::kind).containsExactly(AnnotationKind.values());
        assertThat(all.getFirst().primary().ref()).isEqualTo(lines(SERVICE, 10, 12));
        assertThat(all.getFirst().primary().role()).isEqualTo(AnnotationTarget.Role.PRIMARY);
    }

    @Test
    void theIdStartsWithTheKindAndHasANativePart() {
        assertThat(with("finding:x", "t", Optional.empty()).id()).isEqualTo("finding:x");
        for (String bad : List.of("hint:x", "finding:", "finding", "finding:a b", "finding:‮", "x:finding:1")) {
            assertThatThrownBy(() -> with(bad, "t", Optional.empty()))
                    .as(bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(with("finding:" + "x".repeat(Annotation.ID_MAX - 8), "t", Optional.empty()))
                .isNotNull();
        assertThatThrownBy(() -> with("finding:" + "x".repeat(Annotation.ID_MAX - 7), "t", Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDataMustBeTheKinds() {
        assertThatThrownBy(() ->
                        annotation(AnnotationKind.HINT, "h", AnnotationSource.AGENT, FINDING, lines(SERVICE, 1, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("data of finding on a hint");
    }

    @Test
    void theSourceMustBeOneTheKindAllows() {
        assertThatThrownBy(() ->
                        annotation(AnnotationKind.FINDING, "f", AnnotationSource.GITHUB, FINDING, lines(SERVICE, 1, 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not come from GITHUB");
        assertThat(annotation(AnnotationKind.FINDING, "f", AnnotationSource.USER, FINDING, lines(SERVICE, 1, 1)))
                .isNotNull();
    }

    @Test
    void everyTargetMustHaveAnAnchoringTheKindAllows() {
        assertThatThrownBy(() -> annotation(
                        AnnotationKind.FINDING,
                        "f",
                        AnnotationSource.AGENT,
                        FINDING,
                        lines(SERVICE, 1, 1),
                        symbol(SAVE)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not anchored on SYMBOL");
        AnnotationData note =
                new AnnotationData.GraphNote(AnnotationData.GraphNote.NoteType.CONDITION, Optional.empty());
        assertThatThrownBy(() ->
                        annotation(AnnotationKind.GRAPH_NOTE, "g", AnnotationSource.AGENT, note, lines(DAO, 1, 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(annotation(AnnotationKind.GRAPH_NOTE, "g", AnnotationSource.AGENT, note, symbol(SAVE)))
                .isNotNull();
        assertThat(annotation(AnnotationKind.GRAPH_NOTE, "g", AnnotationSource.AGENT, note, edge()))
                .isNotNull();
    }

    @Test
    void targetsAreOneToTheKindsMost() {
        assertThatThrownBy(() -> annotation(AnnotationKind.FINDING, "f", AnnotationSource.AGENT, FINDING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has a target");
        CodeRef[] twenty = new CodeRef[Annotation.TARGETS_MAX];
        for (int i = 0; i < twenty.length; i++) {
            twenty[i] = lines(SERVICE, i + 1, i + 1);
        }
        assertThat(annotation(AnnotationKind.FINDING, "f", AnnotationSource.AGENT, FINDING, twenty)
                        .targets())
                .hasSize(Annotation.TARGETS_MAX);
        CodeRef[] twentyOne = java.util.Arrays.copyOf(twenty, twenty.length + 1);
        twentyOne[twenty.length] = lines(DAO, 1, 1);
        assertThatThrownBy(() -> annotation(AnnotationKind.FINDING, "f", AnnotationSource.AGENT, FINDING, twentyOne))
                .isInstanceOf(IllegalArgumentException.class);
        AnnotationData hint = new AnnotationData.Hint(AnnotationData.Hint.HintKind.QUESTION);
        assertThatThrownBy(() -> annotation(
                        AnnotationKind.HINT,
                        "h",
                        AnnotationSource.AGENT,
                        hint,
                        lines(SERVICE, 1, 1),
                        lines(SERVICE, 2, 2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at most 1 targets");
    }

    @Test
    void targetsAreCopied() {
        List<AnnotationTarget> targets = new ArrayList<>();
        targets.add(AnnotationTarget.of(lines(SERVICE, 1, 1), AnnotationTarget.Role.PRIMARY));
        Annotation a = AnnotationFixtures.everyKind().getFirst();
        Annotation copy = new Annotation(
                a.id(),
                a.kind(),
                a.source(),
                targets,
                a.title(),
                a.excerpt(),
                a.status(),
                a.data(),
                a.provenance(),
                a.owner());
        targets.add(AnnotationTarget.of(lines(SERVICE, 2, 2), AnnotationTarget.Role.RELATED));
        assertThat(copy.targets()).hasSize(1);
    }

    @Test
    void titleAndExcerptAreBoundedByCodePoints() {
        String title = "😀".repeat(Annotation.TITLE_MAX);
        assertThat(with("finding:x", title, Optional.empty()).title()).isEqualTo(title);
        assertThatThrownBy(() -> with("finding:x", title + "a", Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> with("finding:x", " ", Optional.empty())).isInstanceOf(IllegalArgumentException.class);
        String excerpt = "é".repeat(Annotation.EXCERPT_MAX);
        assertThat(with("finding:x", "t", Optional.of(excerpt)).excerpt()).contains(excerpt);
        assertThatThrownBy(() -> with("finding:x", "t", Optional.of(excerpt + "a")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cutKeepsShortTextAndEndsLongTextWithAnEllipsis() {
        assertThat(Annotation.cut("short", 10)).isEqualTo("short");
        assertThat(Annotation.cut("abcdef", 6)).isEqualTo("abcdef");
        assertThat(Annotation.cut("abcdefg", 6)).isEqualTo("abcde…");
        assertThat(Annotation.cut("😀😀😀", 2)).isEqualTo("😀…");
        assertThat(Annotation.cut("  ", 10)).isEqualTo("(untitled)");
        assertThatThrownBy(() -> Annotation.cut("a", 0)).isInstanceOf(IllegalArgumentException.class);
        String cut = Annotation.cut("x".repeat(1000), Annotation.TITLE_MAX);
        assertThat(cut.codePointCount(0, cut.length())).isEqualTo(Annotation.TITLE_MAX);
    }

    @Test
    void withTargetsResolvesInPlaceAndKeepsRefsAndRoles() {
        Annotation a = AnnotationFixtures.everyKind().getFirst();
        ResolvedRef moved = ResolvedRef.placed(ResolvedRef.State.MOVED, lines(SERVICE, 11, 13), true);
        ResolvedRef lost = ResolvedRef.unplaced(ResolvedRef.State.LOST, "the lines are gone");
        Annotation resolved = a.withTargets(List.of(
                a.targets().get(0).withResolved(moved), a.targets().get(1).withResolved(lost)));
        assertThat(resolved.targets().get(0).resolved()).contains(moved);
        assertThat(resolved.targets().get(1).resolved()).contains(lost);
        assertThat(resolved.id()).isEqualTo(a.id());
        assertThat(resolved.targets().get(0).ref()).isEqualTo(a.targets().get(0).ref());

        assertThatThrownBy(() -> a.withTargets(List.of(a.targets().get(0))))
                .isInstanceOf(IllegalArgumentException.class);
        AnnotationTarget otherRef = AnnotationTarget.of(lines(DAO, 99, 99), AnnotationTarget.Role.PRIMARY);
        assertThatThrownBy(() -> a.withTargets(List.of(otherRef, a.targets().get(1))))
                .isInstanceOf(IllegalArgumentException.class);
        AnnotationTarget otherRole = AnnotationTarget.of(a.targets().get(0).ref(), AnnotationTarget.Role.SITE);
        assertThatThrownBy(() -> a.withTargets(List.of(otherRole, a.targets().get(1))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aBaseSideRefIsATargetLikeAnyOther() {
        Annotation evidence = AnnotationFixtures.everyKind().getLast();
        assertThat(evidence.primary().ref().side()).isEqualTo(Side.BASE);
        assertThat(evidence.provenance().commit()).isEqualTo(HEAD);
    }
}
