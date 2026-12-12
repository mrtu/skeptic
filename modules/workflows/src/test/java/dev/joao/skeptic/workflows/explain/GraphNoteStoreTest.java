package dev.joao.skeptic.workflows.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.graphnote.GraphNotes;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.store.TestDatabase;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** {@code submit_graph_note}'s sink over the findings store maps every field and every answer. */
class GraphNoteStoreTest {
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    static final JobId JOB = JobId.of("01JF00000000000000000000A1");

    final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    final MutableClock clock = new MutableClock();
    final GraphNotes notes = GraphNotes.sqlite(db.dataSource(), new UlidGenerator(clock, new Random(3)), clock);
    final GraphNoteSink sink = GraphNoteStore.of(notes);

    @AfterEach
    void tearDown() {
        db.close();
    }

    static GraphNoteSink.Note note(PrNumber pr, String text) {
        return new GraphNoteSink.Note(
                JOB,
                pr,
                GraphNoteSink.Run.ASK,
                HEAD,
                BASE,
                Side.BASE,
                SymbolId.of("a.A#run()"),
                Optional.of(new GraphNoteSink.Call(
                        SymbolId.of("a.B#save()"),
                        ReferenceKind.METHOD_REF,
                        Confidence.NAME,
                        Optional.of(new GraphNoteSink.Site(RepoPath.of("src/a/A.java"), 7)))),
                GraphNoteSink.NoteType.EFFECT,
                text);
    }

    @Test
    void everyFieldReachesTheStore() {
        GraphNoteSink.Result result = sink.add(note(PrNumber.of(5), "writes the cache"));

        String id = ((GraphNoteSink.Result.Stored) result).id();
        assertThat(notes.notes(PrNumber.of(5))).singleElement().satisfies(n -> {
            assertThat(n.id()).isEqualTo(id);
            assertThat(n.job()).isEqualTo(JOB);
            assertThat(n.run()).isEqualTo(GraphNotes.RunKind.ASK);
            assertThat(n.head()).isEqualTo(HEAD);
            assertThat(n.commit()).isEqualTo(BASE);
            assertThat(n.side()).isEqualTo(Side.BASE);
            assertThat(n.symbol()).isEqualTo(SymbolId.of("a.A#run()"));
            assertThat(n.note()).isEqualTo(GraphNotes.NoteType.EFFECT);
            assertThat(n.text()).isEqualTo("writes the cache");
            assertThat(n.edge())
                    .contains(new GraphNotes.Edge(
                            SymbolId.of("a.B#save()"),
                            ReferenceKind.METHOD_REF,
                            Confidence.NAME,
                            Optional.of(new GraphNotes.Site(RepoPath.of("src/a/A.java"), 7))));
        });
    }

    @Test
    void everyAnswerIsMapped() {
        String id = ((GraphNoteSink.Result.Stored) sink.add(note(PrNumber.of(5), "first"))).id();

        assertThat(sink.add(note(PrNumber.of(5), "first"))).isEqualTo(new GraphNoteSink.Result.Duplicate(id));
        assertThat(sink.add(note(PrNumber.of(6), "elsewhere"))).isInstanceOf(GraphNoteSink.Result.Refused.class);
        for (int i = 0; i < 9; i++) {
            sink.add(note(PrNumber.of(5), "more " + i));
        }
        assertThat(sink.add(note(PrNumber.of(5), "past the cap"))).isEqualTo(new GraphNoteSink.Result.Capped(10));
    }
}
