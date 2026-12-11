package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationKinds;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Behaviour every {@link AnnotationProvider} must have ({@code docs/design/code-refs-and-annotations.md} §3.4). The
 * implementation supplies a provider over its own fixtures and a query at which it has at least two annotations, at
 * least one with a target on a file.
 */
public abstract class AnnotationProviderContract {

    /** The provider over the implementation's fixtures. */
    protected abstract AnnotationProvider create();

    /** A query, with no filters, at which the provider has at least two annotations, one of them on a file. */
    protected abstract AnnotationQuery query();

    private List<Annotation> all(AnnotationProvider provider) {
        AnnotationBatch batch = provider.annotations(query());
        assertThat(batch.state()).as(batch.detail().orElse("")).isEqualTo(AnnotationBatch.State.OK);
        return batch.items();
    }

    @Test
    void hasAShortStableName() {
        AnnotationProvider provider = create();
        assertThat(provider.name()).matches("[a-z][a-z-]{0,39}");
        assertThat(create().name()).isEqualTo(provider.name());
    }

    @Test
    void theFixtureQueryHasNoFilterAndFindsAnnotations() {
        assertThat(query().kinds()).isEmpty();
        assertThat(query().sources()).isEmpty();
        assertThat(query().paths()).isEmpty();
        List<Annotation> items = all(create());
        assertThat(items).hasSizeGreaterThanOrEqualTo(2);
        assertThat(items)
                .anySatisfy(a -> assertThat(a.targets())
                        .anySatisfy(t -> assertThat(t.ref().path()).isPresent()));
    }

    @Test
    void servesOnlyTheKindsItDeclaresFromSourcesTheRegistryAllows() {
        AnnotationProvider provider = create();
        assertThat(provider.kinds()).isNotEmpty();
        for (Annotation a : all(provider)) {
            assertThat(provider.kinds()).as(a.id()).contains(a.kind());
            assertThat(AnnotationKinds.spec(a.kind()).sources()).as(a.id()).contains(a.source());
        }
    }

    @Test
    void askingTwiceGivesTheSameAnnotations() {
        AnnotationProvider provider = create();
        assertThat(all(provider)).isEqualTo(all(provider));
    }

    @Test
    void theKindFilterIsExact() {
        AnnotationProvider provider = create();
        List<Annotation> all = all(provider);
        for (AnnotationKind kind : AnnotationKind.values()) {
            AnnotationBatch filtered = provider.annotations(query().withKinds(Set.of(kind)));
            assertThat(filtered.items())
                    .as(kind.key())
                    .isEqualTo(all.stream().filter(a -> a.kind() == kind).toList());
        }
        Set<AnnotationKind> two =
                EnumSet.copyOf(all.stream().map(Annotation::kind).limit(2).toList());
        assertThat(provider.annotations(query().withKinds(two)).items())
                .isEqualTo(all.stream().filter(a -> two.contains(a.kind())).toList());
    }

    @Test
    void theSourceFilterIsExact() {
        AnnotationProvider provider = create();
        List<Annotation> all = all(provider);
        for (AnnotationSource source : AnnotationSource.values()) {
            AnnotationBatch filtered = provider.annotations(query().withSources(Set.of(source)));
            assertThat(filtered.items())
                    .as(source.name())
                    .isEqualTo(all.stream().filter(a -> a.source() == source).toList());
        }
    }

    @Test
    void thePathFilterKeepsEveryAnnotationOnTheFileAndOnlyThoseOrSymbolOnlyOnes() {
        AnnotationProvider provider = create();
        List<Annotation> all = all(provider);
        Set<RepoPath> paths = new TreeSet<>();
        all.forEach(a -> a.targets().forEach(t -> t.ref().path().ifPresent(paths::add)));
        for (RepoPath path : paths) {
            AnnotationQuery onePath = query().withPaths(Set.of(path));
            List<Annotation> filtered = provider.annotations(onePath).items();
            List<Annotation> onFile = all.stream()
                    .filter(a -> a.targets().stream()
                            .anyMatch(t -> t.ref().path().filter(path::equals).isPresent()))
                    .toList();
            assertThat(filtered).as(path.value()).containsAll(onFile);
            assertThat(filtered).as(path.value()).allMatch(onePath::wantsPathsOf);
            assertThat(all).as(path.value()).containsAll(filtered);
        }
    }

    @Test
    void aFileWithNoAnnotationsKeepsOnlySymbolOnlyOnes() {
        AnnotationQuery nowhere = query().withPaths(Set.of(RepoPath.of("no/such/file-in-the-fixtures.txt")));
        for (Annotation a : create().annotations(nowhere).items()) {
            assertThat(a.targets())
                    .as(a.id())
                    .anySatisfy(t -> assertThat(t.ref().path()).isEmpty());
        }
    }

    @Test
    void aPrWithoutAnnotationsHasNone() {
        AnnotationQuery other = new AnnotationQuery(
                PrNumber.of(query().pr().value() + 1_000_000),
                query().head(),
                query().mergeBase(),
                Set.of(),
                Set.of(),
                Set.of());
        assertThat(create().annotations(other).items()).isEmpty();
    }
}
