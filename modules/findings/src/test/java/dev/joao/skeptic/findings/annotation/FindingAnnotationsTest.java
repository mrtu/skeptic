package dev.joao.skeptic.findings.annotation;

import static dev.joao.skeptic.findings.annotation.AnnotationFixture.A;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.ANCHORS;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.B;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.PR;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.anchor;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.at;
import static dev.joao.skeptic.findings.annotation.AnnotationFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.AnnotationStatus.Tone;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FindingAnnotationsTest {

    static final String KEY_1 = "01JF0000000000000000000001";
    static final String KEY_2 = "01JF0000000000000000000002";
    static final Instant PROPOSED_AT = Instant.parse("2026-12-10T09:00:00Z");

    static FindingView view(
            String key, FindingOrigin origin, FindingStatus status, List<Anchor> anchors, List<FlowStep> flow) {
        return new FindingView(
                FindingKey.of(key),
                PR,
                FindingFileId.parse(PR.value() + "-W" + key.substring(key.length() - 1)),
                Severity.WARNING,
                "Finding " + key,
                Optional.of(Introduced.INTRODUCED),
                origin,
                status,
                anchors,
                flow);
    }

    static FlowStep step(Optional<String> symbol, Optional<String> path, OptionalInt line, String note) {
        return new FlowStep(symbol.map(SymbolId::of), path.map(RepoPath::of), line, note, false);
    }

    static Proposal evidence(String id, String finding, List<Anchor> anchors, List<String> changedSince) {
        PendingEdit edit = new PendingEdit(
                EditId.of(id),
                PR,
                FindingKey.of(finding),
                new EditPayload.Text(
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        anchors),
                "claude",
                PROPOSED_AT,
                EditOrigin.AGENT_PROPOSAL,
                Optional.of(new PendingEdit.Proposed(
                        JobId.of("01JF00000000000000000000J1"), Optional.empty(), "The caller never checks it")));
        return new Proposal(
                edit,
                ProposalKind.EVIDENCE,
                new Proposal.Basis(FindingStatus.OPEN, Severity.WARNING, Optional.empty(), List.of()),
                changedSince);
    }

    /** Two findings at {@code head}: one by the agent with a flow, one the user added. */
    static List<FindingView> views() {
        return List.of(
                view(
                        KEY_1,
                        FindingOrigin.SUBMISSION,
                        FindingStatus.OPEN,
                        List.of(
                                anchor("head", B, Side.HEAD, 8, 8, AnchorRole.RELATED),
                                anchor("head", A, Side.HEAD, 5, 6, AnchorRole.PRIMARY)),
                        List.of(
                                step(Optional.of("a.A#run()"), Optional.of(A), OptionalInt.of(5), "enters here"),
                                step(Optional.empty(), Optional.of(B), OptionalInt.of(3), "reads B"),
                                step(Optional.empty(), Optional.empty(), OptionalInt.empty(), "nowhere"),
                                step(Optional.of("a.B#save()"), Optional.empty(), OptionalInt.empty(), "saves"))),
                view(
                        KEY_2,
                        FindingOrigin.HUMAN,
                        FindingStatus.FIXED,
                        List.of(anchor("head", A, Side.HEAD, 10, 10, AnchorRole.PRIMARY)),
                        List.of(step(Optional.empty(), Optional.of(A), OptionalInt.of(10), "a human's flow"))));
    }

    static FindingAnnotations provider(List<FindingView> views, List<Proposal> proposals) {
        return new FindingAnnotations(
                AnnotationFixture.findings(views), pr -> pr.equals(PR) ? proposals : List.of(), ANCHORS, () -> "v1");
    }

    private static Annotation byId(List<Annotation> items, String id) {
        return items.stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow(() -> new AssertionError(id));
    }

    @Test
    void aFindingHasOneTargetPerAnchorThePrimaryFirstAndItsOwnStatusAndData() {
        List<Annotation> items =
                provider(views(), List.of()).annotations(at("head")).items();

        Annotation f = byId(items, "finding:" + KEY_1);
        assertThat(f.kind()).isEqualTo(AnnotationKind.FINDING);
        assertThat(f.source()).isEqualTo(AnnotationSource.AGENT);
        assertThat(f.targets())
                .extracting(AnnotationTarget::role)
                .containsExactly(AnnotationTarget.Role.PRIMARY, AnnotationTarget.Role.RELATED);
        assertThat(f.primary().ref())
                .isEqualTo(CodeRef.lines(sha("head"), Side.HEAD, RepoPath.of(A), LineRange.of(5, 6)));
        assertThat(f.status().state()).isEqualTo("OPEN");
        assertThat(f.status().tone()).isEqualTo(Tone.ATTENTION);
        assertThat(f.data())
                .isEqualTo(new AnnotationData.Finding(Severity.WARNING, FindingFileId.parse(PR.value() + "-W1")));
        assertThat(f.owner().id()).isEqualTo(KEY_1);
        assertThat(f.provenance().commit()).isEqualTo(sha("head"));
        assertThat(f.provenance().outOfDate()).isEmpty();
        assertThat(f.provenance().at()).isEqualTo(dev.joao.skeptic.core.id.Ulid.timestamp(KEY_1));

        Annotation human = byId(items, "finding:" + KEY_2);
        assertThat(human.source()).as("a finding the user added").isEqualTo(AnnotationSource.USER);
        assertThat(human.status().tone()).as("closed findings are done").isEqualTo(Tone.DONE);
    }

    @Test
    void anchorsAtTheHeadAreCurrentAndOlderOnesAreCarriedThroughTheAnchorService() {
        List<Annotation> atHead =
                provider(views(), List.of()).annotations(at("head")).items();
        assertThat(byId(atHead, "finding:" + KEY_1)
                        .primary()
                        .resolved()
                        .orElseThrow()
                        .state())
                .isEqualTo(ResolvedRef.State.CURRENT);

        List<Annotation> atHead2 =
                provider(views(), List.of()).annotations(at("head2")).items();
        Annotation f = byId(atHead2, "finding:" + KEY_1);
        ResolvedRef moved = f.primary().resolved().orElseThrow();
        assertThat(moved.state()).isEqualTo(ResolvedRef.State.MOVED);
        assertThat(moved.at().orElseThrow())
                .isEqualTo(CodeRef.lines(sha("head2"), Side.HEAD, RepoPath.of(A), LineRange.of(7, 8)));
        assertThat(moved.inDiff()).as("the app knows the PR's files").isFalse();
        ResolvedRef lost = f.targets().get(1).resolved().orElseThrow();
        assertThat(lost.state()).as("line 8 of B was rewritten").isEqualTo(ResolvedRef.State.LOST);
        assertThat(lost.reason().orElseThrow()).contains(sha("head2").shortHex());
        assertThat(f.provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);

        Annotation unchanged = byId(atHead2, "finding:" + KEY_2);
        assertThat(unchanged
                        .primary()
                        .resolved()
                        .orElseThrow()
                        .at()
                        .orElseThrow()
                        .lines())
                .contains(LineRange.of(12, 12));
    }

    @Test
    void flowStepsAreSymbolOrLinesRefsAtTheReviewHeadLeftForTheAppToResolve() {
        List<Annotation> items =
                provider(views(), List.of()).annotations(at("head2")).items();
        List<Annotation> steps =
                items.stream().filter(a -> a.kind() == AnnotationKind.FLOW_STEP).toList();

        assertThat(steps)
                .extracting(Annotation::id)
                .as("the step with neither a symbol nor a line is left out, and a human finding has no flow steps")
                .containsExactly("flow-step:" + KEY_1 + ":1", "flow-step:" + KEY_1 + ":2", "flow-step:" + KEY_1 + ":4");
        CodeRef first = steps.get(0).primary().ref();
        assertThat(first.anchoring()).isEqualTo(CodeRef.Anchoring.SYMBOL);
        assertThat(first.commit()).as("the finding's review head").isEqualTo(sha("head"));
        assertThat(first.lines()).contains(LineRange.line(5));
        assertThat(steps.get(1).primary().ref())
                .isEqualTo(CodeRef.lines(sha("head"), Side.HEAD, RepoPath.of(B), LineRange.line(3)));
        assertThat(steps.get(2).primary().ref())
                .isEqualTo(CodeRef.symbol(sha("head"), Side.HEAD, SymbolId.of("a.B#save()")));
        assertThat(steps).allSatisfy(s -> {
            assertThat(s.primary().resolved()).isEmpty();
            assertThat(s.primary().role()).isEqualTo(AnnotationTarget.Role.STEP);
            assertThat(s.owner().id()).isEqualTo(KEY_1);
        });
        assertThat(steps.get(2).data()).isEqualTo(new AnnotationData.FlowStep(4, false));
        assertThat(steps.get(0).title()).isEqualTo("enters here");
    }

    @Test
    void aStepOnAFileWhoseAnchorsAreAllBaseIsABaseRefAtTheirCommit() {
        FindingView deleted = view(
                KEY_1,
                FindingOrigin.SUBMISSION,
                FindingStatus.OPEN,
                List.of(
                        anchor("head", A, Side.HEAD, 5, 5, AnchorRole.PRIMARY),
                        anchor("base", B, Side.BASE, 2, 2, AnchorRole.RELATED)),
                List.of(step(Optional.empty(), Optional.of(B), OptionalInt.of(2), "was here")));

        Annotation step = provider(List.of(deleted), List.of()).annotations(at("head")).items().stream()
                .filter(a -> a.kind() == AnnotationKind.FLOW_STEP)
                .findFirst()
                .orElseThrow();

        assertThat(step.primary().ref())
                .isEqualTo(CodeRef.lines(sha("base"), Side.BASE, RepoPath.of(B), LineRange.line(2)));
    }

    @Test
    void aFindingWithoutAnAnchorARefCanHoldIsLeftOut() {
        Anchor hostile = new Anchor(
                sha("head"),
                RepoPath.of("src/‮evil.java"),
                Side.HEAD,
                LineRange.line(1),
                "0".repeat(64),
                AnchorRole.PRIMARY,
                false);
        FindingView view = view(KEY_1, FindingOrigin.SUBMISSION, FindingStatus.OPEN, List.of(hostile), List.of());

        assertThat(provider(List.of(view), List.of()).annotations(at("head")).items())
                .isEmpty();
    }

    @Test
    void aWaitingProposalsAnchorsAreItsEvidenceAllRelated() {
        Proposal fresh = evidence(
                "01JF00000000000000000000E1",
                KEY_1,
                List.of(
                        anchor("head", A, Side.HEAD, 2, 3, AnchorRole.RELATED),
                        anchor("base", B, Side.BASE, 4, 4, AnchorRole.RELATED)),
                List.of());
        Proposal stale = evidence(
                "01JF00000000000000000000E2",
                KEY_1,
                List.of(anchor("head", B, Side.HEAD, 1, 1, AnchorRole.RELATED)),
                List.of("severity"));

        List<Annotation> items =
                provider(views(), List.of(fresh, stale)).annotations(at("head")).items();

        Annotation e = byId(items, "proposal-evidence:01JF00000000000000000000E1");
        assertThat(e.targets()).hasSize(2).allSatisfy(t -> {
            assertThat(t.role()).isEqualTo(AnnotationTarget.Role.RELATED);
            assertThat(t.resolved().orElseThrow().state()).isEqualTo(ResolvedRef.State.CURRENT);
        });
        assertThat(e.targets().get(1).ref().side()).isEqualTo(Side.BASE);
        assertThat(e.title()).isEqualTo("The caller never checks it");
        assertThat(e.data()).isEqualTo(new AnnotationData.ProposalEvidence("01JF00000000000000000000E1", "evidence"));
        assertThat(e.status().state()).isEqualTo("proposed");
        assertThat(e.owner().id()).isEqualTo(KEY_1);
        assertThat(e.provenance().at()).isEqualTo(PROPOSED_AT);
        assertThat(e.provenance().job()).contains(JobId.of("01JF00000000000000000000J1"));
        assertThat(e.provenance().by()).contains("claude");
        assertThat(byId(items, "proposal-evidence:01JF00000000000000000000E2")
                        .status()
                        .state())
                .isEqualTo("stale");
    }

    @Test
    void aProposalWithoutAnchorsHasNoEvidence() {
        PendingEdit edit = new PendingEdit(
                EditId.of("01JF00000000000000000000E3"),
                PR,
                FindingKey.of(KEY_1),
                new EditPayload.SeverityChange(Severity.WARNING, Severity.NIT),
                "claude",
                PROPOSED_AT,
                EditOrigin.AGENT_PROPOSAL,
                Optional.of(new PendingEdit.Proposed(JobId.of("01JF00000000000000000000J1"), Optional.empty(), "r")));
        Proposal severity = new Proposal(
                edit,
                ProposalKind.SEVERITY,
                new Proposal.Basis(FindingStatus.OPEN, Severity.WARNING, Optional.empty(), List.of()),
                List.of());

        assertThat(provider(views(), List.of(severity)).annotations(at("head")).items())
                .noneMatch(a -> a.kind() == AnnotationKind.PROPOSAL_EVIDENCE);
    }

    @Test
    void aKindFilterWithoutEvidenceNeverReadsTheProposals() {
        List<String> calls = new ArrayList<>();
        FindingAnnotations provider = new FindingAnnotations(
                AnnotationFixture.findings(views()),
                pr -> {
                    calls.add("read");
                    return List.of();
                },
                ANCHORS,
                () -> "v1");

        provider.annotations(at("head").withKinds(Set.of(AnnotationKind.FINDING)));

        assertThat(calls).isEmpty();
        assertThat(provider.version(PR)).isEqualTo("v1");
        assertThat(provider.name()).isEqualTo("findings");
    }

    @Test
    void anOpenFindingIsColouredBySeverityAndAClosedOneIsDone() {
        assertThat(FindingAnnotations.tone(Severity.BLOCKER)).isEqualTo(Tone.DANGER);
        assertThat(FindingAnnotations.tone(Severity.WARNING)).isEqualTo(Tone.ATTENTION);
        assertThat(FindingAnnotations.tone(Severity.SUGGESTION)).isEqualTo(Tone.ACCENT);
        assertThat(FindingAnnotations.tone(Severity.NIT)).isEqualTo(Tone.NEUTRAL);
        List<Anchor> anchors = List.of(anchor("head", A, Side.HEAD, 5, 5, AnchorRole.PRIMARY));
        for (FindingStatus closed : List.of(FindingStatus.FIXED, FindingStatus.NOT_RELEVANT, FindingStatus.VOIDED)) {
            assertThat(FindingAnnotations.status(view(KEY_1, FindingOrigin.FILE, closed, anchors, List.of()))
                            .tone())
                    .as(closed.name())
                    .isEqualTo(Tone.DONE);
        }
        for (FindingStatus open : List.of(FindingStatus.DRAFT, FindingStatus.OPEN, FindingStatus.REGRESSED)) {
            assertThat(FindingAnnotations.status(view(KEY_1, FindingOrigin.FILE, open, anchors, List.of())))
                    .as(open.name())
                    .isEqualTo(dev.joao.skeptic.core.annotation.AnnotationStatus.of(open.name(), Tone.ATTENTION));
        }
    }
}
