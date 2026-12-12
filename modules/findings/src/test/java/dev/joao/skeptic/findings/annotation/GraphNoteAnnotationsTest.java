package dev.joao.skeptic.findings.annotation;

import static dev.joao.skeptic.findings.annotation.AnnotationFixture.A;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.PR;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.at;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.AnnotationStatus;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.findings.graphnote.GraphNotes;
import dev.joao.skeptic.findings.graphnote.GraphNotes.Edge;
import dev.joao.skeptic.findings.graphnote.GraphNotes.NoteType;
import dev.joao.skeptic.findings.graphnote.GraphNotes.RunKind;
import dev.joao.skeptic.findings.graphnote.GraphNotes.Site;
import dev.joao.skeptic.findings.graphnote.GraphNotes.StoredNote;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GraphNoteAnnotationsTest {

    static final JobId JOB = JobId.of("01JF00000000000000000000J1");
    static final SymbolId CALLER = SymbolId.of("a.A#run()");
    static final SymbolId CALLEE = SymbolId.of("a.B#save(int)");

    static StoredNote note(String id, String head, Optional<Edge> edge, NoteType type, String text) {
        return new StoredNote(
                id,
                PR,
                JOB,
                RunKind.REVIEW,
                sha(head),
                sha(head),
                Side.HEAD,
                CALLER,
                edge,
                type,
                text,
                Instant.parse("2026-12-12T10:00:00Z"));
    }

    static Optional<Edge> call(int line) {
        return Optional.of(
                new Edge(CALLEE, ReferenceKind.CALL, Confidence.DISPATCH, Optional.of(new Site(RepoPath.of(A), line))));
    }

    static List<StoredNote> notes() {
        return List.of(
                note("01JF00000000000000000000N1", "head", Optional.empty(), NoteType.CONDITION, "when x is true"),
                note("01JF00000000000000000000N2", "head", call(5), NoteType.GUARD, "only on a cache miss"),
                note(
                        "01JF00000000000000000000N3",
                        "head",
                        Optional.of(new Edge(CALLEE, ReferenceKind.METHOD_REF, Confidence.NAME, Optional.empty())),
                        NoteType.EFFECT,
                        "y".repeat(250)));
    }

    static GraphNotes source(List<StoredNote> stored) {
        return new GraphNotes() {
            @Override
            public Added add(NewNote note) {
                throw new UnsupportedOperationException("read-only");
            }

            @Override
            public List<StoredNote> notes(PrNumber pr) {
                return stored.stream().filter(n -> n.pr().equals(pr)).toList();
            }

            @Override
            public int count(JobId job) {
                return 0;
            }

            @Override
            public String version(PrNumber pr) {
                return "v" + stored.size();
            }
        };
    }

    static GraphNoteAnnotations provider(List<StoredNote> stored) {
        return new GraphNoteAnnotations(source(stored));
    }

    @Test
    void aMethodNoteIsASymbolRefAndACallNoteAnEdgeRefAtItsSite() {
        List<Annotation> items = provider(notes()).annotations(at("head")).items();

        assertThat(items)
                .extracting(Annotation::id)
                .containsExactly(
                        "graph-note:01JF00000000000000000000N1",
                        "graph-note:01JF00000000000000000000N2",
                        "graph-note:01JF00000000000000000000N3");
        assertThat(items).allSatisfy(a -> {
            assertThat(a.kind()).isEqualTo(AnnotationKind.GRAPH_NOTE);
            assertThat(a.source()).isEqualTo(AnnotationSource.AGENT);
            assertThat(a.provenance().job()).contains(JOB);
            assertThat(a.provenance().commit()).isEqualTo(sha("head"));
            assertThat(a.provenance().outOfDate()).isEmpty();
            assertThat(a.status()).isEqualTo(AnnotationStatus.of("current", AnnotationStatus.Tone.ACCENT));
            assertThat(a.owner().kind()).isEqualTo("graph-note");
        });
        Annotation method = items.get(0);
        assertThat(method.primary().ref()).isEqualTo(CodeRef.symbol(sha("head"), Side.HEAD, CALLER));
        assertThat(method.title()).isEqualTo("when x is true");
        assertThat(method.data())
                .isEqualTo(new AnnotationData.GraphNote(AnnotationData.GraphNote.NoteType.CONDITION, Optional.empty()));
        Annotation call = items.get(1);
        assertThat(call.primary().ref())
                .isEqualTo(CodeRef.call(sha("head"), Side.HEAD, CALLER, CALLEE, RepoPath.of(A), LineRange.line(5)));
        assertThat(call.data())
                .isEqualTo(new AnnotationData.GraphNote(
                        AnnotationData.GraphNote.NoteType.GUARD, Optional.of(Confidence.DISPATCH)));
        Annotation noSite = items.get(2);
        assertThat(noSite.primary().ref()).isEqualTo(CodeRef.edge(sha("head"), Side.HEAD, CALLER, CALLEE));
        assertThat(noSite.title()).hasSize(Annotation.TITLE_MAX).endsWith("…");
        assertThat(noSite.excerpt()).contains("y".repeat(250));
    }

    @Test
    void aNoteOfAnOlderHeadIsStaleAndARepeatAtANewerHeadHidesIt() {
        List<StoredNote> stored = List.of(
                note("01JF00000000000000000000N1", "head", Optional.empty(), NoteType.NOTE, "repeated"),
                note("01JF00000000000000000000N2", "head", Optional.empty(), NoteType.NOTE, "only at head"),
                note("01JF00000000000000000000N3", "head2", Optional.empty(), NoteType.NOTE, "repeated"));

        List<Annotation> items = provider(stored).annotations(at("head2")).items();

        assertThat(items)
                .extracting(Annotation::id)
                .containsExactly("graph-note:01JF00000000000000000000N2", "graph-note:01JF00000000000000000000N3");
        assertThat(items.get(0).provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
        assertThat(items.get(0).status().state()).isEqualTo("stale");
        assertThat(items.get(1).provenance().outOfDate()).isEmpty();
    }

    @Test
    void thePathFilterKeepsCallsInTheFileAndSymbolOnlyNotes() {
        var query = at("head").withPaths(Set.of(RepoPath.of(AnnotationFixture.B)));

        assertThat(provider(notes()).annotations(query).items())
                .extracting(Annotation::id)
                .containsExactly("graph-note:01JF00000000000000000000N1", "graph-note:01JF00000000000000000000N3");
    }

    @Test
    void otherKindsOrSourcesGetNothing() {
        var query = at("head").withKinds(Set.of(AnnotationKind.HINT));
        assertThat(provider(notes()).annotations(query).items()).isEmpty();
        assertThat(provider(notes())
                        .annotations(at("head").withSources(Set.of(AnnotationSource.USER)))
                        .items())
                .isEmpty();
        assertThat(provider(notes()).version(PR)).isEqualTo("v3");
    }

    @Test
    void aPrNoRunLeftNotesOnHasNotRun() {
        var batch = provider(List.of()).annotations(at("head"));

        assertThat(batch.state()).isEqualTo(dev.joao.skeptic.core.annotation.AnnotationBatch.State.NOT_RUN);
        assertThat(batch.detail()).hasValueSatisfying(d -> assertThat(d).contains("graph notes"));
        assertThat(provider(notes()).annotations(at("head")).state())
                .isEqualTo(dev.joao.skeptic.core.annotation.AnnotationBatch.State.OK);
    }
}
