package dev.joao.skeptic.analyse.internal.changes;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AnnotationsTest {
    @Test
    void aResolvedAndAnUnresolvedNameOfOneAnnotationAreTheSame() {
        assertThat(Annotations.same(List.of("org.junit.jupiter.api.Test"), List.of("Test")))
                .isTrue();
        assertThat(Annotations.same(List.of("Test"), List.of("org.junit.jupiter.api.Test")))
                .isTrue();
    }

    @Test
    void orderDoesNotMatter() {
        assertThat(Annotations.same(List.of("A", "b.B"), List.of("b.B", "A"))).isTrue();
    }

    @Test
    void twoQualifiedNamesMustAgree() {
        assertThat(Annotations.same(List.of("javax.annotation.Nullable"), List.of("org.jspecify.annotations.Nullable")))
                .isFalse();
        assertThat(Annotations.same(
                        List.of("org.jspecify.annotations.Nullable", "Override"),
                        List.of("Override", "org.jspecify.annotations.Nullable")))
                .isTrue();
    }

    @Test
    void anAddedOrRemovedAnnotationDiffers() {
        assertThat(Annotations.same(List.of("A"), List.of("A", "B"))).isFalse();
        assertThat(Annotations.same(List.of("A", "A"), List.of("A"))).isFalse();
        assertThat(Annotations.same(List.of(), List.of())).isTrue();
    }
}
