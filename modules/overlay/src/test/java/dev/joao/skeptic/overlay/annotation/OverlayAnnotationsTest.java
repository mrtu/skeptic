package dev.joao.skeptic.overlay.annotation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.testing.InMemoryOverlay;
import dev.joao.skeptic.overlay.annotation.OverlayAnnotations.Symbols;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OverlayAnnotationsTest {

    static final PrNumber PR = PrNumber.of(7);
    static final CommitSha HEAD = CommitSha.of("a".repeat(40));
    static final CommitSha BASE = CommitSha.of("c".repeat(40));
    static final CommitSha OVERLAY = CommitSha.of("d".repeat(40));
    static final Instant LISTED = Instant.parse("2026-12-11T08:00:00Z");
    static final Instant LOADED = Instant.parse("2026-12-11T09:00:00Z");
    static final SymbolId SAVE = SymbolId.of("a.Service#save()");
    static final SymbolId RUN = SymbolId.of("a.Service#run()");
    static final SymbolId QUIET = SymbolId.of("a.Service#quiet()");
    static final String FILE = "src/a/Service.java";
    static final String EVIDENCE = "src/a/Guard.java";

    static InMemoryOverlay overlay() {
        return new InMemoryOverlay(Optional.of(OVERLAY))
                .note(new OverlayNote(
                        "polymon", "contract", Optional.of(SAVE), Optional.of(RepoPath.of(FILE)), "Saves once", false))
                .note(new OverlayNote(
                        "polymon",
                        "flag",
                        Optional.of(SAVE),
                        Optional.of(RepoPath.of(EVIDENCE)),
                        "Security boundary " + EVIDENCE + ":3",
                        false))
                .note(new OverlayNote(
                        "my module",
                        "logic",
                        Optional.of(RUN),
                        Optional.of(RepoPath.of(FILE)),
                        "x".repeat(300),
                        true,
                        true));
    }

    static OverlayAnnotations provider(Optional<Instant> loadedAt) {
        return OverlayAnnotations.of(
                overlay(),
                (pr, head) ->
                        pr.equals(PR) ? Optional.of(new Symbols(List.of(SAVE, RUN, QUIET), LISTED)) : Optional.empty(),
                () -> loadedAt);
    }

    static AnnotationQuery query() {
        return AnnotationQuery.all(PR, HEAD, BASE);
    }

    @Test
    void notesAreOverlayNotesAndFlagsOnTheSymbolAtTheViewedCommit() {
        List<Annotation> items =
                provider(Optional.of(LOADED)).annotations(query()).items();

        assertThat(items)
                .extracting(Annotation::kind)
                .containsExactly(AnnotationKind.OVERLAY_NOTE, AnnotationKind.OVERLAY_FLAG, AnnotationKind.OVERLAY_NOTE);
        Annotation contract = items.get(0);
        assertThat(contract.source()).isEqualTo(AnnotationSource.OVERLAY);
        assertThat(contract.id()).isEqualTo("overlay-note:" + OverlayAnnotations.hash(SAVE) + ":1");
        assertThat(contract.primary().ref())
                .as("a contract note names its entry's file, the symbol's")
                .isEqualTo(new CodeRef(
                        HEAD,
                        Side.HEAD,
                        Optional.of(RepoPath.of(FILE)),
                        Optional.empty(),
                        Optional.of(SAVE),
                        Optional.empty()));
        assertThat(contract.data()).isEqualTo(new AnnotationData.OverlayNote("polymon", "contract", false));
        assertThat(contract.status().state()).isEqualTo("current");
        assertThat(contract.provenance())
                .isEqualTo(new AnnotationProvenance(
                        Optional.empty(), OVERLAY, LOADED, Optional.empty(), Optional.empty()));

        Annotation flag = items.get(1);
        assertThat(flag.id()).isEqualTo("overlay-flag:" + OverlayAnnotations.hash(SAVE) + ":2");
        assertThat(flag.primary().ref())
                .as("a flag names its evidence's file, not the symbol's")
                .isEqualTo(CodeRef.symbol(HEAD, Side.HEAD, SAVE));
        assertThat(flag.data()).isEqualTo(new AnnotationData.OverlayFlag("polymon", "flag"));
        assertThat(flag.status().state()).isEqualTo("flagged");

        Annotation stale = items.get(2);
        assertThat(stale.data())
                .as("a module name with a space is made a token")
                .isEqualTo(new AnnotationData.OverlayNote("my_module", "logic", true));
        assertThat(stale.status().state()).isEqualTo("stale");
        assertThat(stale.provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.OVERLAY_CHANGED);
        assertThat(stale.title()).hasSize(Annotation.TITLE_MAX);
        assertThat(stale.excerpt().orElseThrow()).hasSize(300);
    }

    @Test
    void withoutALoadTimeTheNotesTakeTheSymbolsListingTime() {
        assertThat(provider(Optional.empty()).annotations(query()).items())
                .allSatisfy(a -> assertThat(a.provenance().at()).isEqualTo(LISTED));
    }

    @Test
    void theOverlayOffIsOffWithItsReasonNeverAnEmptyList() {
        AnnotationBatch batch =
                OverlayAnnotations.off("skeptic.overlay.checkout is not set").annotations(query());

        assertThat(batch.state()).isEqualTo(AnnotationBatch.State.OFF);
        assertThat(batch.detail()).contains("skeptic.overlay.checkout is not set");
        assertThat(OverlayAnnotations.off(" ").annotations(query()).detail()).contains("The overlay is off");
        assertThat(OverlayAnnotations.off("x").version(PR, HEAD)).isEqualTo("off");
    }

    @Test
    void noChangedSymbolsYetIsNotRun() {
        AnnotationBatch batch = OverlayAnnotations.of(overlay(), (pr, head) -> Optional.empty(), Optional::empty)
                .annotations(query());

        assertThat(batch.state()).isEqualTo(AnnotationBatch.State.NOT_RUN);
    }

    @Test
    void anotherKindReadsNoNotes() {
        List<SymbolId> asked = new ArrayList<>();
        InMemoryOverlay counting = overlay();
        OverlayAnnotations provider = OverlayAnnotations.of(
                new dev.joao.skeptic.core.overlay.OverlayQuery() {
                    @Override
                    public Optional<CommitSha> overlayCommit() {
                        return counting.overlayCommit();
                    }

                    @Override
                    public Optional<String> moduleOf(RepoPath path) {
                        return counting.moduleOf(path);
                    }

                    @Override
                    public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                        asked.add(symbol);
                        return counting.forSymbol(symbol, viewed);
                    }

                    @Override
                    public List<OverlayNote> forModule(String module, CommitSha viewed) {
                        return counting.forModule(module, viewed);
                    }
                },
                (pr, head) -> Optional.of(new Symbols(List.of(SAVE), LISTED)),
                Optional::empty);

        assertThat(provider.annotations(query().withKinds(Set.of(AnnotationKind.FINDING)))
                        .items())
                .isEmpty();
        assertThat(asked).isEmpty();
        assertThat(provider.version(PR, HEAD)).startsWith(OVERLAY.hex());
    }
}
