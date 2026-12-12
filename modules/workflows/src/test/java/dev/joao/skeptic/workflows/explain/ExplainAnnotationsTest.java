package dev.joao.skeptic.workflows.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CodeRefs;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.AnnotationProviderContract;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.explain.ExplanationRepository;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The stage-note provider over AI-9's explanation storage, and REF-4's edges and citations stored with it (V024): the
 * newest explanation that kept a story, one annotation per stage note at its head, on the call when the note has an
 * edge, stale with the head or the overlay.
 */
class ExplainAnnotationsTest {
    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    static final CommitSha NEXT = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");
    static final JobId PLAN = JobId.of("01JF5Q7A00000000000000PA01");
    static final String RUN = "a.Svc#run(boolean)";
    static final String SAVE = "a.Dao#save(int)";
    static final String SVC = "src/a/Svc.java";

    final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    final ExplanationRepository repository = new ExplanationRepository(db.dataSource());

    @AfterEach
    void tearDown() {
        db.close();
    }

    static Explanation explanation() {
        return new Explanation(
                List.of(
                        new Explanation.Story(
                                "S1",
                                "Run saves [[1]].",
                                List.of(
                                        new Explanation.StageNote(
                                                RUN,
                                                "Calls save when the flag is set [[2]].",
                                                Optional.of(new Explanation.StageEdge(SAVE, SVC, 14, "DISPATCH"))),
                                        new Explanation.StageNote(SAVE, "z".repeat(600)))),
                        new Explanation.Story("S2", "Nothing more.", List.of())),
                0,
                List.of(),
                List.of(
                        new Explanation.Citation(1, CodeRef.symbol(HEAD, Side.HEAD, SymbolId.of(SAVE))),
                        new Explanation.Citation(
                                3, CodeRef.lines(BASE, Side.BASE, RepoPath.of(SVC), LineRange.of(2, 3)))),
                1);
    }

    /** A finished explanation of {@code head}, with its overlay modules. */
    Explanations.Stored explained(String id, String job, CommitSha head, Optional<Explanation> explanation) {
        repository.request(new Explanations.Request(
                id, PR, head, BASE, PLAN, "claude-opus-5-5", "medium", Instant.parse("2026-12-11T10:00:00Z")));
        JobId j = JobId.of(job);
        repository.queued(id, j);
        repository.claim(id, j, Instant.parse("2026-12-11T10:00:01Z"));
        repository.started(
                j,
                List.of(new Explanations.ModuleCommit("core", Optional.of("abc"))),
                new BigDecimal("1"),
                Path.of("/runs/x"));
        repository.finish(
                j,
                explanation.isPresent() ? JobStatus.SUCCEEDED : JobStatus.NEEDS_ATTENTION,
                Optional.empty(),
                Optional.empty(),
                explanation,
                Instant.parse("2026-12-11T10:02:00Z"));
        return repository.find(id).orElseThrow();
    }

    static ExplainOverlay overlay(String commit) {
        return new ExplainOverlay() {
            @Override
            public Optional<String> moduleOf(RepoPath path) {
                return Optional.empty();
            }

            @Override
            public Optional<String> commitOf(String module, CommitSha viewed) {
                return Optional.of(commit);
            }

            @Override
            public List<dev.joao.skeptic.core.overlay.OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                return List.of();
            }
        };
    }

    ExplainAnnotations provider() {
        return new ExplainAnnotations(repository, overlay("abc"));
    }

    @Test
    void edgesAndCitationsAreStoredAndReadBack() {
        Explanations.Stored stored =
                explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));

        assertThat(stored.stories()).isEqualTo(explanation().stories());
        assertThat(stored.refs()).isEqualTo(explanation().refs());
        assertThat(stored.refsDropped()).isEqualTo(1);
        assertThat(db.jdbc()
                        .sql("SELECT refs_json FROM explanation")
                        .query(String.class)
                        .single())
                .contains(CodeRefs.format(CodeRef.symbol(HEAD, Side.HEAD, SymbolId.of(SAVE))));
    }

    @Test
    void anExplanationBeforeRefsHasNone() {
        Explanations.Stored stored = explained(
                "01JF5Q7A0000000000000REQ01",
                "01JF5Q7A00000000000000J0B1",
                HEAD,
                Optional.of(new Explanation(
                        List.of(new Explanation.Story("S1", "x", List.of(new Explanation.StageNote(RUN, "n")))),
                        0,
                        List.of())));

        assertThat(stored.refs()).isEmpty();
        assertThat(stored.refsDropped()).isZero();
        assertThat(stored.stories().getFirst().stageNotes().getFirst().edge()).isEmpty();
    }

    @Test
    void aStoredRefThatNoLongerParsesIsLeftOut() {
        explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));
        db.jdbc()
                .sql("UPDATE explanation SET refs_json = ?")
                .param("[{\"n\":1,\"ref\":\"skeptic:nope\"},{\"n\":0,\"ref\":\""
                        + CodeRefs.format(CodeRef.symbol(HEAD, Side.HEAD, SymbolId.of(SAVE)))
                        + "\"},{\"n\":2,\"ref\":\"" + CodeRefs.format(CodeRef.symbol(HEAD, Side.HEAD, SymbolId.of(RUN)))
                        + "\"}]")
                .update();

        assertThat(repository.find("01JF5Q7A0000000000000REQ01").orElseThrow().refs())
                .containsExactly(new Explanation.Citation(2, CodeRef.symbol(HEAD, Side.HEAD, SymbolId.of(RUN))));
    }

    @Test
    void eachStageNoteIsAnAnnotationOnItsSymbolOrItsCall() {
        explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));

        AnnotationBatch batch = provider().annotations(AnnotationQuery.all(PR, HEAD, BASE));

        assertThat(batch.state()).isEqualTo(AnnotationBatch.State.OK);
        List<Annotation> items = batch.items();
        assertThat(items)
                .extracting(Annotation::id)
                .containsExactly(
                        "stage-note:01JF5Q7A0000000000000REQ01:S1:1", "stage-note:01JF5Q7A0000000000000REQ01:S1:2");
        Annotation onCall = items.get(0);
        assertThat(onCall.kind()).isEqualTo(AnnotationKind.STAGE_NOTE);
        assertThat(onCall.source()).isEqualTo(AnnotationSource.AGENT);
        assertThat(onCall.primary().ref())
                .isEqualTo(CodeRef.call(
                        HEAD, Side.HEAD, SymbolId.of(RUN), SymbolId.of(SAVE), RepoPath.of(SVC), LineRange.line(14)));
        assertThat(onCall.data()).isEqualTo(new AnnotationData.StageNote("S1", 1));
        assertThat(onCall.title()).isEqualTo("Calls save when the flag is set [[2]].");
        assertThat(onCall.owner().kind()).isEqualTo("explanation");
        assertThat(onCall.owner().id()).isEqualTo("01JF5Q7A0000000000000REQ01");
        assertThat(onCall.provenance().job()).contains(JobId.of("01JF5Q7A00000000000000J0B1"));
        assertThat(onCall.provenance().commit()).isEqualTo(HEAD);
        assertThat(onCall.provenance().by()).contains("claude-opus-5-5");
        assertThat(onCall.provenance().outOfDate()).isEmpty();
        assertThat(onCall.status().state()).isEqualTo("current");
        Annotation onSymbol = items.get(1);
        assertThat(onSymbol.primary().ref()).isEqualTo(CodeRef.symbol(HEAD, Side.HEAD, SymbolId.of(SAVE)));
        assertThat(onSymbol.data()).isEqualTo(new AnnotationData.StageNote("S1", 2));
        assertThat(onSymbol.title()).hasSize(Annotation.TITLE_MAX);
        assertThat(onSymbol.excerpt()).hasValueSatisfying(x -> assertThat(x).hasSize(Annotation.EXCERPT_MAX));
    }

    @Test
    void theNotesGoStaleWithTheHeadOrTheOverlay() {
        explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));

        List<Annotation> atNext =
                provider().annotations(AnnotationQuery.all(PR, NEXT, BASE)).items();
        assertThat(atNext).allSatisfy(a -> {
            assertThat(a.provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
            assertThat(a.status().state()).isEqualTo("stale");
            assertThat(a.primary().ref().commit()).isEqualTo(HEAD);
        });
        List<Annotation> overlayMoved = new ExplainAnnotations(repository, overlay("def"))
                .annotations(AnnotationQuery.all(PR, HEAD, BASE))
                .items();
        assertThat(overlayMoved)
                .isNotEmpty()
                .allSatisfy(a -> assertThat(a.provenance().outOfDate())
                        .contains(AnnotationProvenance.OutOfDate.OVERLAY_CHANGED));
        assertThat(new ExplainAnnotations(repository, overlay("def")).version(PR, HEAD))
                .isNotEqualTo(provider().version(PR, HEAD));
    }

    @Test
    void theNewestExplanationThatKeptAStoryIsServedAndWithoutOneTheProviderHasNotRun() {
        ExplainAnnotations provider = provider();
        assertThat(provider.annotations(AnnotationQuery.all(PR, HEAD, BASE)).state())
                .isEqualTo(AnnotationBatch.State.NOT_RUN);
        String before = provider.version(PR, HEAD);

        explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));
        explained("01JF5Q7A0000000000000REQ02", "01JF5Q7A00000000000000J0B2", NEXT, Optional.empty());

        assertThat(provider.annotations(AnnotationQuery.all(PR, HEAD, BASE)).items())
                .allSatisfy(a -> assertThat(a.owner().id()).isEqualTo("01JF5Q7A0000000000000REQ01"));
        assertThat(provider.version(PR, HEAD)).isNotEqualTo(before).startsWith("01JF5Q7A0000000000000REQ01");
        assertThat(provider.annotations(AnnotationQuery.all(PrNumber.of(7), HEAD, BASE))
                        .state())
                .isEqualTo(AnnotationBatch.State.NOT_RUN);
        assertThat(provider.annotations(AnnotationQuery.all(PR, HEAD, BASE).withKinds(Set.of(AnnotationKind.HINT)))
                        .items())
                .isEmpty();
    }

    @Test
    void thePathFilterKeepsCallsInTheFileAndSymbolOnlyNotes() {
        explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));

        assertThat(provider()
                        .annotations(
                                AnnotationQuery.all(PR, HEAD, BASE).withPaths(Set.of(RepoPath.of("src/Other.java"))))
                        .items())
                .extracting(Annotation::id)
                .containsExactly("stage-note:01JF5Q7A0000000000000REQ01:S1:2");
    }

    @Nested
    class Contract extends AnnotationProviderContract {
        @Override
        protected AnnotationProvider create() {
            if (repository.of(PR).isEmpty()) {
                explained("01JF5Q7A0000000000000REQ01", "01JF5Q7A00000000000000J0B1", HEAD, Optional.of(explanation()));
            }
            return provider();
        }

        @Override
        protected AnnotationQuery query() {
            return AnnotationQuery.all(PR, HEAD, BASE);
        }
    }
}
