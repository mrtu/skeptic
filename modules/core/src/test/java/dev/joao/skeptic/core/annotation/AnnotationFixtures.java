package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.annotation.AnnotationStatus.Tone;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** One valid annotation of every kind, on two files and some symbols. */
final class AnnotationFixtures {
    static final CommitSha HEAD = CommitSha.of("c".repeat(40));
    static final CommitSha BASE = CommitSha.of("b".repeat(40));
    static final RepoPath SERVICE = RepoPath.of("src/main/java/a/Service.java");
    static final RepoPath DAO = RepoPath.of("src/main/java/a/Dao.java");
    static final SymbolId SAVE = SymbolId.of("a.Service#save(a.Item)");
    static final SymbolId INSERT = SymbolId.of("a.Dao#insert(a.Item)");
    static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");

    private AnnotationFixtures() {}

    static CodeRef lines(RepoPath path, int start, int end) {
        return CodeRef.lines(HEAD, Side.HEAD, path, LineRange.of(start, end));
    }

    static CodeRef symbol(SymbolId symbol) {
        return CodeRef.symbol(HEAD, Side.HEAD, symbol);
    }

    static CodeRef edge() {
        return CodeRef.edge(HEAD, Side.HEAD, SAVE, INSERT);
    }

    static Annotation annotation(
            AnnotationKind kind, String nativeId, AnnotationSource source, AnnotationData data, CodeRef... refs) {
        List<AnnotationTarget> targets = new java.util.ArrayList<>();
        for (int i = 0; i < refs.length; i++) {
            targets.add(AnnotationTarget.of(
                    refs[i], i == 0 ? AnnotationTarget.Role.PRIMARY : AnnotationTarget.Role.RELATED));
        }
        return new Annotation(
                kind.key() + ":" + nativeId,
                kind,
                source,
                targets,
                "A " + kind.key(),
                Optional.of("An excerpt"),
                AnnotationStatus.of("OPEN", Tone.ATTENTION),
                data,
                AnnotationProvenance.at(HEAD, AT),
                AnnotationOwner.of(kind.key(), nativeId));
    }

    /** One of every kind, in {@link AnnotationKind} order. */
    static List<Annotation> everyKind() {
        return List.of(
                annotation(
                        AnnotationKind.FINDING,
                        "01JF000000000000000000000A",
                        AnnotationSource.AGENT,
                        new AnnotationData.Finding(Severity.WARNING, Optional.empty()),
                        lines(SERVICE, 10, 12),
                        lines(DAO, 3, 3)),
                annotation(
                        AnnotationKind.HINT,
                        "h1",
                        AnnotationSource.AGENT,
                        new AnnotationData.Hint(AnnotationData.Hint.HintKind.RISK),
                        lines(SERVICE, 20, 20)),
                annotation(
                        AnnotationKind.GITHUB_THREAD,
                        "PRRT_1",
                        AnnotationSource.GITHUB,
                        new AnnotationData.GithubThread(false, false, 2),
                        lines(DAO, 7, 7)),
                annotation(
                        AnnotationKind.GRAPH_NOTE,
                        "g1",
                        AnnotationSource.USER,
                        new AnnotationData.GraphNote(
                                AnnotationData.GraphNote.NoteType.GUARD, Optional.of(Confidence.RESOLVED)),
                        edge()),
                annotation(
                        AnnotationKind.FLOW_STEP,
                        "01JF000000000000000000000A:1",
                        AnnotationSource.AGENT,
                        new AnnotationData.FlowStep(1, false),
                        symbol(SAVE)),
                annotation(
                        AnnotationKind.IMPACTED_POINT,
                        "S1:2",
                        AnnotationSource.ANALYSIS,
                        new AnnotationData.ImpactedPoint("S1", List.of("body")),
                        symbol(INSERT)),
                annotation(
                        AnnotationKind.STORY_NODE,
                        "S1:1",
                        AnnotationSource.ANALYSIS,
                        new AnnotationData.StoryNode("S1", 1, Optional.of(EdgeProvenance.RESOLVED)),
                        edge()),
                annotation(
                        AnnotationKind.STAGE_NOTE,
                        "e1:S1:1",
                        AnnotationSource.AGENT,
                        new AnnotationData.StageNote("S1", 1),
                        symbol(SAVE)),
                annotation(
                        AnnotationKind.SIGNAL,
                        "p1:0",
                        AnnotationSource.ANALYSIS,
                        new AnnotationData.Signal("new-public-api", 0.5),
                        CodeRef.file(HEAD, Side.HEAD, SERVICE)),
                annotation(
                        AnnotationKind.OVERLAY_NOTE,
                        "polymon:n1",
                        AnnotationSource.OVERLAY,
                        new AnnotationData.OverlayNote("polymon", "invariant", false),
                        symbol(SAVE)),
                annotation(
                        AnnotationKind.OVERLAY_FLAG,
                        "polymon:f1",
                        AnnotationSource.OVERLAY,
                        new AnnotationData.OverlayFlag("polymon", "hot-path"),
                        symbol(INSERT)),
                annotation(
                        AnnotationKind.PROPOSAL_EVIDENCE,
                        "edit1",
                        AnnotationSource.AGENT,
                        new AnnotationData.ProposalEvidence("edit1", "severity"),
                        CodeRef.lines(BASE, Side.BASE, DAO, LineRange.of(1, 2))));
    }
}
