package dev.joao.skeptic.overlay.read;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.testing.InMemoryOverlay;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The fake keeps a note's by-name marker as the reader fills it (wave UXa review, OVL1-11), also when it goes stale. */
class InMemoryOverlayByNameTest {
    private static final CommitSha OVERLAY = CommitSha.of("a".repeat(40));
    private static final CommitSha CHANGED = CommitSha.of("b".repeat(40));
    private static final SymbolId SYMBOL = SymbolId.of("io.example.A#run()");
    private static final String FILE = "src/A.java";

    @Test
    void aGuessStaysAGuessWhenItsFileChanged() {
        InMemoryOverlay o = new InMemoryOverlay(Optional.of(OVERLAY))
                .changed(CHANGED, FILE)
                .note(new OverlayNote(
                        "m", "contract", Optional.of(SYMBOL), Optional.of(RepoPath.of(FILE)), "Runs.", false, true));

        assertThat(o.forSymbol(SYMBOL, OVERLAY)).singleElement().satisfies(n -> {
            assertThat(n.byName()).isTrue();
            assertThat(n.stale()).isFalse();
        });
        assertThat(o.forSymbol(SYMBOL, CHANGED)).singleElement().satisfies(n -> {
            assertThat(n.byName()).as("the stale copy keeps the marker").isTrue();
            assertThat(n.stale()).isTrue();
        });
    }

    @Test
    void aNoteWithoutTheMarkerIsNoGuess() {
        OverlayNote note =
                new OverlayNote("m", "contract", Optional.of(SYMBOL), Optional.of(RepoPath.of(FILE)), "Runs.", false);
        assertThat(note.byName()).isFalse();
        InMemoryOverlay o =
                new InMemoryOverlay(Optional.of(OVERLAY)).changed(CHANGED, FILE).note(note);
        assertThat(o.forSymbol(SYMBOL, CHANGED))
                .singleElement()
                .satisfies(n -> assertThat(n.byName()).isFalse());
    }
}
