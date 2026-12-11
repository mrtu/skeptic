package dev.joao.skeptic.index.internal.entry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import org.eclipse.jdt.core.dom.AST;
import org.junit.jupiter.api.Test;

class EntryNotesTest {

    @Test
    void aVisitorThatThrowsCostsItsKindOnlyAndLeavesANote() {
        EntryNotes notes = new EntryNotes();
        UnitVisitor failing = context -> {
            throw new IllegalStateException("boom");
        };
        UnitContext context = new UnitContext(
                AST.newAST(AST.getJLSLatest(), false).newCompilationUnit(), RepoPath.of("a/B.java"), "", null);

        new EntryPointVisitors.Guarded("REST", failing, notes).visit(context);

        assertThat(notes.drain()).containsExactly("a/B.java: REST entry points skipped: IllegalStateException: boom.");
        assertThat(notes.drain()).isEmpty();
    }

    @Test
    void keepsTheFirstNotesAndCountsTheRest() {
        EntryNotes notes = new EntryNotes();
        for (int i = 0; i < EntryNotes.MAX_NOTES + 3; i++) {
            notes.add("note " + i);
        }

        assertThat(notes.drain())
                .hasSize(EntryNotes.MAX_NOTES + 1)
                .startsWith("note 0")
                .endsWith("And 3 more entry point notes.");
    }

    @Test
    void everyDefaultVisitorSharesTheNotes() {
        EntryNotes notes = new EntryNotes();

        assertThat(EntryPointVisitors.all(notes))
                .hasSize(8)
                .allSatisfy(v -> assertThat(((EntryNotes.Noting) v).notes()).isSameAs(notes));
    }
}
