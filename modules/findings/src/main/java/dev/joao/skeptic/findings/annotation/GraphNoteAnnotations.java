package dev.joao.skeptic.findings.annotation;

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
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.graphnote.GraphNotes;
import dev.joao.skeptic.findings.graphnote.GraphNotes.StoredNote;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The PR's graph notes as annotations ({@code docs/design/code-refs-and-annotations.md} §4): {@code graph-note:<id>},
 * one target, the method as a symbol ref or the call as an edge ref (at its call site when the index gave one), at the
 * commit the note was checked at. Source AGENT, data the note's type and, on a call, the edge's confidence.
 *
 * <p>A note written at an older head is served {@code HEAD_CHANGED}, labelled {@code stale}, never dropped or
 * rewritten: the app re-anchors it. When the same note (side, target, text) was written at several heads, only the
 * newest is served. Read-only.
 */
public final class GraphNoteAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "graph-notes";

    private final GraphNotes notes;

    public GraphNoteAnnotations(GraphNotes notes) {
        this.notes = notes;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return Set.of(AnnotationKind.GRAPH_NOTE);
    }

    /** A token that changes whenever what this provider serves for the PR may have. */
    public String version(PrNumber pr) {
        return notes.version(pr);
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        if (!query.wants(AnnotationKind.GRAPH_NOTE, AnnotationSource.AGENT)) {
            return AnnotationBatch.ok(List.of());
        }
        List<StoredNote> stored = new ArrayList<>(notes.notes(query.pr()));
        if (stored.isEmpty()) {
            return AnnotationBatch.empty(AnnotationBatch.State.NOT_RUN, "No run has left graph notes on this PR yet");
        }
        // Newest first, so a note repeated at a later head hides its older copies
        java.util.Collections.reverse(stored);
        Set<String> seen = new HashSet<>();
        List<Annotation> out = new ArrayList<>();
        for (StoredNote note : stored) {
            if (!seen.add(sameness(note))) {
                continue;
            }
            Annotation a = annotation(note, query);
            if (query.wantsPathsOf(a)) {
                out.add(a);
            }
        }
        java.util.Collections.reverse(out);
        return AnnotationBatch.ok(out);
    }

    private static String sameness(StoredNote note) {
        return note.side() + "\u0000" + note.symbol().value() + "\u0000"
                + note.edge()
                        .map(e -> e.callee().value() + "\u0000"
                                + e.site().map(s -> s.line()).orElse(0))
                        .orElse("")
                + "\u0000" + note.text();
    }

    /** The note's target: its symbol, or its call at the site when known. */
    public static CodeRef ref(StoredNote note) {
        if (note.edge().isEmpty()) {
            return CodeRef.symbol(note.commit(), note.side(), note.symbol());
        }
        GraphNotes.Edge edge = note.edge().get();
        if (edge.site().isEmpty()) {
            return CodeRef.edge(note.commit(), note.side(), note.symbol(), edge.callee());
        }
        GraphNotes.Site site = edge.site().get();
        return CodeRef.call(
                note.commit(), note.side(), note.symbol(), edge.callee(), site.path(), LineRange.line(site.line()));
    }

    private static Annotation annotation(StoredNote note, AnnotationQuery query) {
        boolean current = note.head().equals(query.head());
        String text = note.text();
        boolean long_ = text.codePointCount(0, text.length()) > Annotation.TITLE_MAX;
        return new Annotation(
                "graph-note:" + note.id(),
                AnnotationKind.GRAPH_NOTE,
                AnnotationSource.AGENT,
                List.of(AnnotationTarget.of(ref(note), AnnotationTarget.Role.PRIMARY)),
                Annotation.cut(text, Annotation.TITLE_MAX),
                long_ ? Optional.of(Annotation.cut(text, Annotation.EXCERPT_MAX)) : Optional.empty(),
                current
                        ? AnnotationStatus.of("current", AnnotationStatus.Tone.ACCENT)
                        : AnnotationStatus.of("stale", AnnotationStatus.Tone.NEUTRAL),
                new AnnotationData.GraphNote(
                        AnnotationData.GraphNote.NoteType.valueOf(note.note().name()),
                        note.edge().map(GraphNotes.Edge::confidence)),
                new AnnotationProvenance(
                        Optional.of(note.job()),
                        note.head(),
                        note.at(),
                        Optional.empty(),
                        current ? Optional.empty() : Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED)),
                AnnotationOwner.of("graph-note", note.id()));
    }
}
