package dev.joao.skeptic.core.annotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;
import dev.joao.skeptic.core.testing.InMemoryAnnotations;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class InMemoryAnnotationsTest {
    private static final PrNumber PR = PrNumber.of(18340);

    static InMemoryAnnotations withEveryKind() {
        InMemoryAnnotations provider = InMemoryAnnotations.ofEveryKind("fixtures");
        AnnotationFixtures.everyKind().forEach(a -> provider.add(PR, a));
        return provider;
    }

    static AnnotationQuery query() {
        return AnnotationQuery.all(PR, AnnotationFixtures.HEAD, AnnotationFixtures.BASE);
    }

    /** The fake passes the contract every provider must. */
    @Nested
    class HonoursTheContract extends AnnotationProviderContract {
        @Override
        protected AnnotationProvider create() {
            return withEveryKind();
        }

        @Override
        protected AnnotationQuery query() {
            return InMemoryAnnotationsTest.query();
        }
    }

    @Test
    void servesEveryKindInTheOrderAdded() {
        assertThat(withEveryKind().annotations(query()).items()).isEqualTo(AnnotationFixtures.everyKind());
    }

    @Test
    void addingTheSameIdReplacesIt() {
        InMemoryAnnotations provider = withEveryKind();
        Annotation first = AnnotationFixtures.everyKind().getFirst();
        provider.add(PR, first);
        assertThat(provider.annotations(query()).items())
                .hasSize(AnnotationFixtures.everyKind().size());
    }

    @Test
    void refusesAKindItDoesNotServe() {
        InMemoryAnnotations hints = new InMemoryAnnotations("hints", Set.of(AnnotationKind.HINT));
        assertThatThrownBy(() -> hints.add(PR, AnnotationFixtures.everyKind().getFirst()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(hints.kinds()).containsExactly(AnnotationKind.HINT);
    }

    @Test
    void answersInTheStateItIsTurnedTo() {
        InMemoryAnnotations provider = withEveryKind().turn(AnnotationBatch.State.OFF, "no overlay configured");
        AnnotationBatch batch = provider.annotations(query());
        assertThat(batch.state()).isEqualTo(AnnotationBatch.State.OFF);
        assertThat(batch.detail()).contains("no overlay configured");
        assertThat(batch.items()).isEmpty();
        provider.turn(AnnotationBatch.State.OK, "");
        assertThat(provider.annotations(query()).items()).isNotEmpty();
    }

    @Test
    void throwsWhenFailing() {
        IllegalStateException boom = new IllegalStateException("store closed");
        InMemoryAnnotations provider = withEveryKind().failWith(boom);
        assertThatThrownBy(() -> provider.annotations(query())).isSameAs(boom);
    }
}
