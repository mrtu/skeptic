package dev.joao.skeptic.analyse.changes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ChangeTypesTest {
    private static final Layer LAYER = new Layer("services", 2, false, false);
    private static final CommitSha BASE = new CommitSha("a".repeat(40));
    private static final CommitSha HEAD = new CommitSha("b".repeat(40));
    private static final Optional<SymbolId> ID = Optional.of(SymbolId.of("a.Foo#bar()"));
    private static final Optional<SourceLocation> AT =
            Optional.of(new SourceLocation(RepoPath.of("a/Foo.java"), LineRange.of(3, 5)));

    @Test
    void layerRejectsBadValues() {
        assertThatThrownBy(() -> new Layer(" ", 1, false, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Layer("x", -0.5, false, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Layer("x", Double.NaN, false, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Layer("x", Double.POSITIVE_INFINITY, false, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Layer("x", 1, true, true)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new Layer("docs", 0, false, true).docsOnly()).isTrue();
    }

    @Test
    void addedAndRemovedStandAloneOnTheirSide() {
        ChangedSymbol added = symbol(Optional.empty(), ID, Set.of(ChangeKind.ADDED));
        assertThat(added.id()).isEqualTo(ID.orElseThrow());
        assertThat(added.basePath()).isEmpty();
        assertThat(added.headPath()).contains(RepoPath.of("a/Foo.java"));

        ChangedSymbol removed = symbol(ID, Optional.empty(), Set.of(ChangeKind.REMOVED));
        assertThat(removed.id()).isEqualTo(ID.orElseThrow());
        assertThat(removed.location()).isEqualTo(AT.orElseThrow());

        assertThatThrownBy(() -> symbol(Optional.empty(), ID, Set.of(ChangeKind.ADDED, ChangeKind.BODY)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> symbol(ID, Optional.empty(), Set.of(ChangeKind.BODY)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> symbol(ID, ID, Set.of(ChangeKind.ADDED))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> symbol(ID, ID, Set.of(ChangeKind.REMOVED)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> symbol(ID, ID, Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> symbol(Optional.empty(), Optional.empty(), Set.of(ChangeKind.ADDED)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anIdNeedsALocationOnItsSide() {
        assertThatThrownBy(() -> new ChangedSymbol(
                        ID, ID, SymbolKind.METHOD, Set.of(ChangeKind.BODY), Optional.empty(), AT, List.of(), LAYER))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChangedSymbol(
                        ID, ID, SymbolKind.METHOD, Set.of(ChangeKind.BODY), AT, Optional.empty(), List.of(), LAYER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void kindsAreKeptInDeclarationOrderAndUnmodifiable() {
        ChangedSymbol both = symbol(ID, ID, Set.of(ChangeKind.BODY, ChangeKind.SIGNATURE, ChangeKind.ANNOTATIONS));
        assertThat(both.kinds()).containsExactly(ChangeKind.BODY, ChangeKind.SIGNATURE, ChangeKind.ANNOTATIONS);
        assertThatThrownBy(() -> both.kinds().add(ChangeKind.MOVED)).isInstanceOf(UnsupportedOperationException.class);
        assertThat(both)
                .isEqualTo(symbol(ID, ID, EnumSet.of(ChangeKind.ANNOTATIONS, ChangeKind.SIGNATURE, ChangeKind.BODY)));
    }

    @Test
    void symbolsNeedBothSidesIndexed() {
        ChangedSymbol body = symbol(ID, ID, Set.of(ChangeKind.BODY));
        ChangeSet ready =
                new ChangeSet(BASE, HEAD, IndexAvailability.READY, IndexAvailability.READY, List.of(), List.of(body));
        assertThat(ready.symbolsAvailable()).isTrue();
        assertThatThrownBy(() -> new ChangeSet(
                        BASE, HEAD, IndexAvailability.READY, IndexAvailability.INDEXING, List.of(), List.of(body)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChangeSet(
                        BASE, HEAD, IndexAvailability.FAILED, IndexAvailability.READY, List.of(), List.of(body)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ChangeSet(
                                BASE,
                                HEAD,
                                IndexAvailability.READY,
                                IndexAvailability.NOT_INDEXED,
                                List.of(),
                                List.of())
                        .symbolsAvailable())
                .isFalse();
        assertThat(new ChangeSet(BASE, HEAD, IndexAvailability.FAILED, IndexAvailability.READY, List.of(), List.of())
                        .symbolsAvailable())
                .isFalse();
    }

    @Test
    void symbolsAreCompleteOnlyWhenEveryFilesSymbolsAreKnown() {
        ChangedFile known = file(true);
        ChangedFile unknown = file(false);
        ChangeSet complete = new ChangeSet(
                BASE, HEAD, IndexAvailability.READY, IndexAvailability.READY, 0, 0, List.of(known), List.of());
        ChangeSet partial = new ChangeSet(
                BASE, HEAD, IndexAvailability.READY, IndexAvailability.READY, 0, 2, List.of(known, unknown), List.of());
        ChangeSet notIndexed = new ChangeSet(
                BASE, HEAD, IndexAvailability.READY, IndexAvailability.INDEXING, List.of(known), List.of());

        assertThat(complete.symbolsComplete()).isTrue();
        assertThat(partial.symbolsAvailable()).isTrue();
        assertThat(partial.symbolsComplete()).isFalse();
        assertThat(partial.headSkippedUnits()).isEqualTo(2);
        assertThat(notIndexed.symbolsComplete()).isFalse();
        assertThat(notIndexed.baseSkippedUnits()).isZero();
        assertThatThrownBy(() -> new ChangeSet(
                        BASE, HEAD, IndexAvailability.READY, IndexAvailability.READY, -1, 0, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChangeSet(
                        BASE, HEAD, IndexAvailability.READY, IndexAvailability.READY, 0, -1, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ChangedFile file(boolean symbolsKnown) {
        return new ChangedFile(
                RepoPath.of("a/Foo.java"),
                Optional.of(RepoPath.of("a/Foo.java")),
                dev.joao.skeptic.core.git.ChangeType.MODIFIED,
                LAYER,
                true,
                symbolsKnown,
                List.of(),
                List.of());
    }

    @Test
    void availabilityFollowsTheIndexStatus() {
        assertThat(IndexAvailability.of(Optional.empty())).isEqualTo(IndexAvailability.NOT_INDEXED);
        assertThat(IndexAvailability.of(Optional.of(status(IndexStatus.State.READY))))
                .isEqualTo(IndexAvailability.READY);
        assertThat(IndexAvailability.of(Optional.of(status(IndexStatus.State.INDEXING))))
                .isEqualTo(IndexAvailability.INDEXING);
        assertThat(IndexAvailability.of(Optional.of(status(IndexStatus.State.FAILED))))
                .isEqualTo(IndexAvailability.FAILED);
    }

    private static IndexStatus status(IndexStatus.State state) {
        return new IndexStatus(HEAD, state, 1, 1.0, Map.of());
    }

    private static ChangedSymbol symbol(Optional<SymbolId> base, Optional<SymbolId> head, Set<ChangeKind> kinds) {
        return new ChangedSymbol(
                base,
                head,
                SymbolKind.METHOD,
                kinds,
                base.isPresent() ? AT : Optional.empty(),
                head.isPresent() ? AT : Optional.empty(),
                List.of(),
                LAYER);
    }
}
