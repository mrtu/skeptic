package dev.joao.skeptic.analyse.internal.changes;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FileSymbolsTest {
    private static SymbolFact fact(SymbolKind kind, String id, int start, int end, Optional<String> enclosing) {
        return new SymbolFact(
                SymbolId.of(id),
                kind,
                id,
                id,
                Optional.empty(),
                new SourceLocation(RepoPath.of("A.java"), LineRange.of(start, end)),
                new NamePosition(start, 1, 2),
                enclosing.map(SymbolId::of),
                Set.of(),
                List.of());
    }

    /** One file read by the table and once with a type too long for it, which the owners are scanned for. */
    private static List<SideFacts.FileSymbols> files(int typeEnd) {
        List<SymbolFact> symbols = List.of(
                fact(SymbolKind.CLASS, "a.A", 1, typeEnd, Optional.empty()),
                fact(SymbolKind.FIELD, "a.A#x", 2, 2, Optional.of("a.A")),
                fact(SymbolKind.FIELD, "a.A#y", 2, 2, Optional.of("a.A")),
                fact(SymbolKind.METHOD, "a.A#m()", 3, 6, Optional.of("a.A")),
                fact(SymbolKind.LAMBDA, "a.A#m()$lambda1", 4, 5, Optional.of("a.A#m()")));
        return List.of(new SideFacts.FileSymbols(symbols));
    }

    @Test
    void ownersAreTheSameByTableAndByScan() {
        for (int typeEnd : List.of(10, 5_000_000)) {
            SideFacts.FileSymbols file = files(typeEnd).getFirst();

            assertThat(file.ownersAt(1)).extracting(s -> s.id().value()).containsExactly("a.A");
            assertThat(file.ownersAt(2)).extracting(s -> s.id().value()).containsExactlyInAnyOrder("a.A#x", "a.A#y");
            assertThat(file.ownersAt(4)).extracting(s -> s.id().value()).containsExactly("a.A#m()");
            assertThat(file.ownersAt(8)).extracting(s -> s.id().value()).containsExactly("a.A");
            assertThat(file.ownersAt(typeEnd + 1)).isEmpty();
            assertThat(file.ownersAt(0)).isEmpty();
            assertThat(file.sharesLines(file.ownersAt(2).getFirst())).isTrue();
            assertThat(file.sharesLines(file.ownersAt(4).getFirst())).isFalse();
        }
    }

    @Test
    void ofTwoDeclarationsOfOneLengthTheDeeperOwnsTheLine() {
        SideFacts.FileSymbols file = new SideFacts.FileSymbols(List.of(
                fact(SymbolKind.CLASS, "a.A", 1, 1, Optional.empty()),
                fact(SymbolKind.METHOD, "a.A#m()", 1, 1, Optional.of("a.A"))));

        // The method first, as the innermost. The class opens on the line, so it owns it too (F26-4)
        assertThat(file.ownersAt(1)).extracting(s -> s.id().value()).containsExactly("a.A#m()", "a.A");
        assertThat(file.memberNames(file.topLevel().getFirst())).containsExactly("m()");
    }
}
