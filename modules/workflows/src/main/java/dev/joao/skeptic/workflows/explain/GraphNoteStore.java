package dev.joao.skeptic.workflows.explain;

import dev.joao.skeptic.findings.graphnote.GraphNotes;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import java.util.Optional;

/**
 * {@code submit_graph_note}'s sink over the findings module's {@link GraphNotes} store (REF-4), for every kind of run
 * that writes notes: reviews, asks and explanations. The store enforces the caps and drops repeats, so this only maps
 * one model onto the other. Here because {@code workflows} is the module that sees both {@code mcp} and
 * {@code findings}.
 */
public final class GraphNoteStore {
    private GraphNoteStore() {}

    /** The sink that stores into {@code notes}. */
    public static GraphNoteSink of(GraphNotes notes) {
        return note -> switch (notes.add(map(note))) {
            case GraphNotes.Added.Stored s ->
                new GraphNoteSink.Result.Stored(s.note().id());
            case GraphNotes.Added.Duplicate d -> new GraphNoteSink.Result.Duplicate(d.id());
            case GraphNotes.Added.Capped c -> new GraphNoteSink.Result.Capped(c.max());
            case GraphNotes.Added.Refused r -> new GraphNoteSink.Result.Refused(r.reason());
        };
    }

    static GraphNotes.NewNote map(GraphNoteSink.Note note) {
        Optional<GraphNotes.Edge> edge = note.call()
                .map(c -> new GraphNotes.Edge(
                        c.callee(),
                        c.kind(),
                        c.confidence(),
                        c.site().map(s -> new GraphNotes.Site(s.path(), s.line()))));
        return new GraphNotes.NewNote(
                note.pr(),
                note.job(),
                GraphNotes.RunKind.valueOf(note.run().name()),
                note.head(),
                note.commit(),
                note.side(),
                note.symbol(),
                edge,
                GraphNotes.NoteType.valueOf(note.note().name()),
                note.text());
    }
}
