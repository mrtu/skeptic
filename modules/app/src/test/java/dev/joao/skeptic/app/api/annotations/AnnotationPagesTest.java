package dev.joao.skeptic.app.api.annotations;

import static dev.joao.skeptic.app.api.annotations.RefResolverTest.A;
import static dev.joao.skeptic.app.api.annotations.RefResolverTest.B;
import static dev.joao.skeptic.app.api.annotations.RefResolverTest.BASE;
import static dev.joao.skeptic.app.api.annotations.RefResolverTest.GIT;
import static dev.joao.skeptic.app.api.annotations.RefResolverTest.HEAD;
import static dev.joao.skeptic.app.api.annotations.RefResolverTest.HEAD2;
import static dev.joao.skeptic.app.api.annotations.RefResolverTest.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationOwner;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.AnnotationStatus;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryAnnotations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AnnotationPagesTest {

    static final PrNumber PR = PrNumber.of(5);
    static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");

    static Annotation hint(String id, CodeRef ref) {
        return new Annotation(
                "hint:" + id,
                AnnotationKind.HINT,
                AnnotationSource.AGENT,
                List.of(AnnotationTarget.of(ref, AnnotationTarget.Role.PRIMARY)),
                "Hint " + id,
                Optional.empty(),
                AnnotationStatus.of("ACTIVE", AnnotationStatus.Tone.ACCENT),
                new AnnotationData.Hint(AnnotationData.Hint.HintKind.RISK),
                AnnotationProvenance.at(HEAD, AT),
                AnnotationOwner.of("hint", id));
    }

    static Annotation signal(String id, CodeRef ref) {
        return new Annotation(
                "signal:" + id,
                AnnotationKind.SIGNAL,
                AnnotationSource.ANALYSIS,
                List.of(AnnotationTarget.of(ref, AnnotationTarget.Role.PRIMARY)),
                "Signal " + id,
                Optional.empty(),
                AnnotationStatus.of("signal", AnnotationStatus.Tone.NEUTRAL),
                new AnnotationData.Signal("todo", 1),
                AnnotationProvenance.at(HEAD2, AT),
                AnnotationOwner.of("plan", "5:" + id));
    }

    static CodeRef lines(CommitSha commit, String path, int start, int end) {
        return CodeRef.lines(commit, Side.HEAD, RepoPath.of(path), LineRange.of(start, end));
    }

    /** A provider over fixed answers that counts its reads. */
    static final class Counting implements AnnotationProvider {
        final AtomicInteger reads = new AtomicInteger();
        final InMemoryAnnotations inner;

        Counting(InMemoryAnnotations inner) {
            this.inner = inner;
        }

        @Override
        public String name() {
            return inner.name();
        }

        @Override
        public Set<AnnotationKind> kinds() {
            return inner.kinds();
        }

        @Override
        public AnnotationBatch annotations(AnnotationQuery query) {
            reads.incrementAndGet();
            return inner.annotations(query);
        }
    }

    final AtomicReference<String> hintsVersion = new AtomicReference<>("v1");

    final Counting hints = new Counting(new InMemoryAnnotations("hints", Set.of(AnnotationKind.HINT))
            .add(PR, hint("moved", lines(HEAD, A, 7, 8)))
            .add(PR, hint("unchanged", lines(HEAD, B, 2, 2)))
            .add(PR, hint("current", lines(HEAD2, A, 1, 1))));

    final InMemoryAnnotations plan = new InMemoryAnnotations("plan", Set.of(AnnotationKind.SIGNAL))
            .add(PR, signal("symbol", CodeRef.symbol(HEAD2, Side.HEAD, SymbolId.of(RUN))));

    AnnotationPages pages(DiffSource diffs, List<AnnotationSourceSpec> specs) {
        return new AnnotationPages(specs, GIT, GIT, diffs, RefResolverTest.facts(), (pr, head) -> Map.of());
    }

    AnnotationPages pages() {
        return pages(
                GIT,
                List.of(
                        new AnnotationSourceSpec(hints, (pr, head) -> hintsVersion.get()),
                        new AnnotationSourceSpec(plan, (pr, head) -> "p1")));
    }

    static AnnotationPages.Request request(Set<AnnotationKind> kinds, Set<RepoPath> paths) {
        return new AnnotationPages.Request(PR, HEAD2, BASE, kinds, Set.of(), paths);
    }

    private static Annotation byId(AnnotationPages.Page page, String id) {
        return page.items().stream()
                .filter(a -> a.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError(id));
    }

    @Test
    void everyTargetIsResolvedAgainstTheHeadAndInDiffFollowsThePrsFiles() {
        AnnotationPages.Page page = pages().page(request(Set.of(), Set.of()));

        assertThat(page.items())
                .extracting(Annotation::id)
                .containsExactly("hint:moved", "hint:unchanged", "hint:current", "signal:symbol");
        ResolvedRef moved = byId(page, "hint:moved").primary().resolved().orElseThrow();
        assertThat(moved.state()).isEqualTo(ResolvedRef.State.MOVED);
        assertThat(moved.inDiff()).as("A changed in the PR").isTrue();
        ResolvedRef unchanged =
                byId(page, "hint:unchanged").primary().resolved().orElseThrow();
        assertThat(unchanged.state()).isEqualTo(ResolvedRef.State.UNCHANGED);
        assertThat(unchanged.inDiff()).as("B is not in the PR's diff").isFalse();
        ResolvedRef symbol = byId(page, "signal:symbol").primary().resolved().orElseThrow();
        assertThat(symbol.at().orElseThrow().lines())
                .as("the declaration's lines")
                .contains(LineRange.of(5, 8));
        assertThat(symbol.inDiff()).isTrue();
        assertThat(page.sources())
                .extracting(AnnotationPages.SourceState::source)
                .containsExactly("hints", "plan");
        assertThat(page.sources()).allSatisfy(s -> assertThat(s.state()).isEqualTo(AnnotationBatch.State.OK));
        assertThat(page.cut()).isEmpty();
        assertThat(page.head()).isEqualTo(HEAD2);
        assertThat(page.mergeBase()).isEqualTo(BASE);
    }

    @Test
    void aTargetTheProviderResolvedIsKeptAndOnlyGetsInDiff() {
        CodeRef ref = lines(HEAD, A, 7, 8);
        ResolvedRef byProvider = ResolvedRef.placed(ResolvedRef.State.MOVED, lines(HEAD2, A, 1, 1), false);
        Annotation resolved = hint("given", ref);
        resolved = resolved.withTargets(List.of(resolved.primary().withResolved(byProvider)));
        InMemoryAnnotations provider = new InMemoryAnnotations("hints", Set.of(AnnotationKind.HINT)).add(PR, resolved);

        AnnotationPages.Page page = pages(GIT, List.of(new AnnotationSourceSpec(provider, (pr, head) -> "v")))
                .page(request(Set.of(), Set.of()));

        assertThat(page.items().getFirst().primary().resolved())
                .contains(ResolvedRef.placed(ResolvedRef.State.MOVED, lines(HEAD2, A, 1, 1), true));
    }

    @Test
    void aProviderThatFailsOrIsOffIsReportedNeverAnEmptyListAndTheOthersStillServe() {
        InMemoryAnnotations broken = new InMemoryAnnotations("threads", Set.of(AnnotationKind.GITHUB_THREAD))
                .failWith(new IllegalStateException("database is locked"));
        InMemoryAnnotations off = new InMemoryAnnotations("overlay", Set.of(AnnotationKind.OVERLAY_NOTE))
                .turn(AnnotationBatch.State.OFF, "skeptic.overlay.checkout is not set");

        AnnotationPages.Page page = pages(
                        GIT,
                        List.of(
                                new AnnotationSourceSpec(broken, (pr, head) -> "t"),
                                new AnnotationSourceSpec(off, (pr, head) -> "o"),
                                new AnnotationSourceSpec(hints, (pr, head) -> "h")))
                .page(request(Set.of(), Set.of()));

        assertThat(page.sources())
                .containsExactly(
                        new AnnotationPages.SourceState(
                                "threads",
                                Set.of(AnnotationKind.GITHUB_THREAD),
                                AnnotationBatch.State.FAILED,
                                Optional.of("Reading threads failed: IllegalStateException")),
                        new AnnotationPages.SourceState(
                                "overlay",
                                Set.of(AnnotationKind.OVERLAY_NOTE),
                                AnnotationBatch.State.OFF,
                                Optional.of("skeptic.overlay.checkout is not set")),
                        new AnnotationPages.SourceState(
                                "hints", Set.of(AnnotationKind.HINT), AnnotationBatch.State.OK, Optional.empty()));
        assertThat(page.items()).hasSize(3);
    }

    @Test
    void aKindFilterAsksOnlyTheProvidersOfThoseKinds() {
        AnnotationPages.Page page = pages().page(request(Set.of(AnnotationKind.SIGNAL), Set.of()));

        assertThat(page.sources())
                .extracting(AnnotationPages.SourceState::source)
                .containsExactly("plan");
        assertThat(hints.reads.get()).isZero();
        assertThat(page.items()).extracting(Annotation::id).containsExactly("signal:symbol");
    }

    @Test
    void thePathFilterKeepsAnAnnotationByItsRefOrWhereItResolved() {
        AnnotationPages.Page onA = pages().page(request(Set.of(), Set.of(RepoPath.of(A))));
        assertThat(onA.items())
                .extracting(Annotation::id)
                .as("the symbol-only signal counts in its declaration's file")
                .containsExactly("hint:moved", "hint:current", "signal:symbol");

        AnnotationPages.Page onB = pages().page(request(Set.of(), Set.of(RepoPath.of(B))));
        assertThat(onB.items()).extracting(Annotation::id).containsExactly("hint:unchanged");
    }

    @Test
    void itemsPastTheCapAreCountedByKind() {
        InMemoryAnnotations many = new InMemoryAnnotations("hints", Set.of(AnnotationKind.HINT));
        for (int i = 0; i < AnnotationPages.ITEMS_MAX + 3; i++) {
            many.add(PR, hint("h" + i, lines(HEAD2, B, 1 + i % 10, 1 + i % 10)));
        }

        AnnotationPages.Page page = pages(GIT, List.of(new AnnotationSourceSpec(many, (pr, head) -> "v")))
                .page(request(Set.of(), Set.of()));

        assertThat(page.items()).hasSize(AnnotationPages.ITEMS_MAX);
        assertThat(page.items().getLast().id()).isEqualTo("hint:h" + (AnnotationPages.ITEMS_MAX - 1));
        assertThat(page.cut()).containsExactly(Map.entry(AnnotationKind.HINT, 3));
    }

    @Test
    void resolvedAnswersAreCachedUntilTheProvidersVersionChanges() {
        AnnotationPages pages = pages();
        pages.page(request(Set.of(), Set.of()));
        pages.page(request(Set.of(), Set.of(RepoPath.of(B))));
        assertThat(hints.reads.get())
                .as("the path filter is applied after the cache")
                .isEqualTo(1);

        hintsVersion.set("v2");
        pages.page(request(Set.of(), Set.of()));
        assertThat(hints.reads.get()).isEqualTo(2);

        pages.page(new AnnotationPages.Request(PR, HEAD, BASE, Set.of(), Set.of(), Set.of()));
        assertThat(hints.reads.get()).as("another head").isEqualTo(3);
    }

    @Test
    void theEtagChangesWithAVersionTheHeadOrTheFiltersAndIsStableOtherwise() {
        AnnotationPages pages = pages();
        String first = pages.etag(request(Set.of(), Set.of()));

        assertThat(first).matches("\"[0-9a-f]{32}\"");
        assertThat(pages.etag(request(Set.of(), Set.of()))).isEqualTo(first);
        assertThat(pages.etag(request(Set.of(AnnotationKind.HINT), Set.of()))).isNotEqualTo(first);
        assertThat(pages.etag(request(Set.of(), Set.of(RepoPath.of(A))))).isNotEqualTo(first);
        assertThat(pages.etag(new AnnotationPages.Request(PR, HEAD, BASE, Set.of(), Set.of(), Set.of())))
                .isNotEqualTo(first);
        hintsVersion.set("v2");
        assertThat(pages.etag(request(Set.of(), Set.of()))).isNotEqualTo(first);
        assertThat(hints.reads.get()).as("the tag reads no annotations").isZero();
    }

    @Test
    void aVersionThatCannotBeReadMatchesNothing() {
        AnnotationPages pages = pages(GIT, List.of(new AnnotationSourceSpec(hints, (pr, head) -> {
            throw new IllegalStateException("locked");
        })));

        assertThat(pages.etag(request(Set.of(), Set.of()))).isNotEqualTo(pages.etag(request(Set.of(), Set.of())));
        pages.page(request(Set.of(), Set.of()));
        pages.page(request(Set.of(), Set.of()));
        assertThat(hints.reads.get()).isEqualTo(2);
    }

    @Test
    void aDiffGitCannotMakeLeavesInDiffFalseAndCachesNothing() {
        DiffSource broken = (base, head) -> {
            throw new IllegalStateException("diff timed out");
        };
        AnnotationPages pages = pages(broken, List.of(new AnnotationSourceSpec(hints, (pr, head) -> "v")));

        AnnotationPages.Page page = pages.page(request(Set.of(), Set.of()));
        pages.page(request(Set.of(), Set.of()));

        assertThat(page.items())
                .allSatisfy(a -> assertThat(a.primary().resolved().orElseThrow().inDiff())
                        .isFalse());
        assertThat(hints.reads.get()).isEqualTo(2);
    }

    @Test
    void anAnnotationOfAKindItsProviderDoesNotDeclareIsDropped() {
        List<Annotation> served = new ArrayList<>(List.of(signal("stray", lines(HEAD2, A, 1, 1))));
        AnnotationProvider liar = new AnnotationProvider() {
            @Override
            public String name() {
                return "hints";
            }

            @Override
            public Set<AnnotationKind> kinds() {
                return Set.of(AnnotationKind.HINT);
            }

            @Override
            public AnnotationBatch annotations(AnnotationQuery query) {
                return AnnotationBatch.ok(served);
            }
        };

        assertThat(pages(GIT, List.of(new AnnotationSourceSpec(liar, (pr, head) -> "v")))
                        .page(request(Set.of(), Set.of()))
                        .items())
                .isEmpty();
    }
}
