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
import dev.joao.skeptic.core.annotation.AnnotationStatus.Tone;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.internal.annotation.Drafts;
import dev.joao.skeptic.findings.internal.annotation.Drafts.Draft;
import dev.joao.skeptic.findings.internal.annotation.SqliteAnnotationVersions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Findings with their anchors, their flow steps, and the anchors waiting proposals cite as evidence, as annotations
 * ({@code docs/design/code-refs-and-annotations.md} §3.5). Read-only.
 *
 * <ul>
 *   <li>{@code finding:<key>}: one target per anchor a ref can hold, the primary first, at most 20. A finding without
 *       one is left out. Source {@code USER} for a finding the user added, else {@code AGENT}.
 *   <li>{@code flow-step:<key>:<n>}: a step of an agent finding's flow, at the finding's review head (the commit of its
 *       first HEAD anchor). A symbol makes it a symbol ref, with the step's line when it has a path. A path and line
 *       without a symbol make it lines. A step with neither is left out. BASE only when the finding's anchors on that
 *       path are all BASE (a deleted file).
 *   <li>{@code proposal-evidence:<edit id>}: the anchors of a waiting proposal's text edit, all {@code RELATED}.
 * </ul>
 *
 * <p>Anchors carry a quoted-text hash, so they are resolved here, through {@link AnchorService}'s existing path
 * (§2.6). Flow steps carry none and are left for the app's line and symbol resolution.
 */
public final class FindingAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "findings";

    private static final Set<AnnotationKind> KINDS =
            EnumSet.of(AnnotationKind.FINDING, AnnotationKind.FLOW_STEP, AnnotationKind.PROPOSAL_EVIDENCE);

    private final FindingQuery findings;
    private final Function<PrNumber, List<Proposal>> proposals;
    private final AnchorService anchors;
    private final Supplier<String> version;

    /**
     * @param proposals the PR's waiting proposals, as {@link PendingEdits#proposals(PrNumber)}
     * @param version changes whenever a finding, anchor, flow step or edit does
     */
    public FindingAnnotations(
            FindingQuery findings,
            Function<PrNumber, List<Proposal>> proposals,
            AnchorService anchors,
            Supplier<String> version) {
        this.findings = findings;
        this.proposals = proposals;
        this.anchors = anchors;
        this.version = version;
    }

    /** Over the findings store in {@code skeptic.db}, versioned by its change log. */
    public static FindingAnnotations sqlite(
            DataSource dataSource, FindingQuery findings, PendingEdits edits, AnchorService anchors) {
        return new FindingAnnotations(
                findings, edits::proposals, anchors, SqliteAnnotationVersions.findings(dataSource));
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return KINDS;
    }

    /** A token that changes whenever what this provider serves for the PR may have. */
    public String version(PrNumber pr) {
        return version.get();
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        List<Draft> drafts = new ArrayList<>();
        List<FindingView> views = findings.findings(query.pr());
        for (FindingView view : views) {
            finding(view, query).ifPresent(drafts::add);
            if (view.origin() != FindingOrigin.HUMAN) {
                drafts.addAll(flow(view, query));
            }
        }
        if (query.kinds().isEmpty() || query.kinds().contains(AnnotationKind.PROPOSAL_EVIDENCE)) {
            for (Proposal p : proposals.apply(query.pr())) {
                evidence(p, views, query).ifPresent(drafts::add);
            }
        }
        return AnnotationBatch.ok(Drafts.resolve(drafts, query, anchors));
    }

    private static Optional<Draft> finding(FindingView view, AnnotationQuery query) {
        List<Anchor> referable = Drafts.referable(view.anchors(), Annotation.TARGETS_MAX);
        if (referable.isEmpty()) {
            return Optional.empty();
        }
        List<AnnotationTarget> targets = new ArrayList<>();
        for (int i = 0; i < referable.size(); i++) {
            Anchor a = referable.get(i);
            targets.add(AnnotationTarget.of(
                    a.ref().orElseThrow(),
                    i == 0 && a.role() == AnchorRole.PRIMARY
                            ? AnnotationTarget.Role.PRIMARY
                            : AnnotationTarget.Role.RELATED));
        }
        String key = view.key().value();
        CommitSha made = Drafts.headOf(view.anchors()).orElse(query.head());
        try {
            return Optional.of(new Draft(
                    new Annotation(
                            "finding:" + key,
                            AnnotationKind.FINDING,
                            view.origin() == FindingOrigin.HUMAN ? AnnotationSource.USER : AnnotationSource.AGENT,
                            targets,
                            Annotation.cut(view.title(), Annotation.TITLE_MAX),
                            Optional.empty(),
                            status(view),
                            new AnnotationData.Finding(view.severity(), view.fileId()),
                            provenance(made, Drafts.timeOf(key), Optional.empty(), query),
                            AnnotationOwner.of("finding", key)),
                    referable));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static List<Draft> flow(FindingView view, AnnotationQuery query) {
        List<Draft> steps = new ArrayList<>();
        String key = view.key().value();
        CommitSha made = Drafts.headOf(view.anchors()).orElse(query.head());
        for (int i = 0; i < view.flow().size(); i++) {
            FlowStep step = view.flow().get(i);
            Optional<CodeRef> ref = flowRef(step, view, made);
            if (ref.isEmpty()) {
                continue;
            }
            try {
                steps.add(new Draft(
                        new Annotation(
                                "flow-step:" + key + ":" + (i + 1),
                                AnnotationKind.FLOW_STEP,
                                AnnotationSource.AGENT,
                                List.of(AnnotationTarget.of(ref.get(), AnnotationTarget.Role.STEP)),
                                Annotation.cut(step.note(), Annotation.TITLE_MAX),
                                Optional.empty(),
                                AnnotationStatus.of(view.status().name(), Tone.NEUTRAL),
                                new AnnotationData.FlowStep(i + 1, step.computed()),
                                provenance(made, Drafts.timeOf(key), Optional.empty(), query),
                                AnnotationOwner.of("finding", key)),
                        List.of()));
            } catch (IllegalArgumentException e) {
                // A step a ref cannot hold stays text in the finding's own panel
            }
        }
        return steps;
    }

    /** A flow step's ref, empty when it names neither a symbol nor a line in a file, or holds what a ref refuses. */
    static Optional<CodeRef> flowRef(FlowStep step, FindingView view, CommitSha made) {
        Optional<RepoPath> path = step.path();
        Side side = Side.HEAD;
        CommitSha commit = made;
        if (path.isPresent()) {
            RepoPath p = path.get();
            List<Anchor> onPath =
                    view.anchors().stream().filter(a -> a.path().equals(p)).toList();
            if (!onPath.isEmpty() && onPath.stream().allMatch(a -> a.side() == Side.BASE)) {
                side = Side.BASE;
                commit = onPath.getFirst().commit();
            }
        }
        Optional<LineRange> lines =
                path.isPresent() && step.line().isPresent() && step.line().getAsInt() >= 1
                        ? Optional.of(LineRange.line(step.line().getAsInt()))
                        : Optional.empty();
        try {
            if (step.symbol().isPresent()) {
                return Optional.of(new CodeRef(
                        commit,
                        side,
                        lines.isPresent() ? path : Optional.empty(),
                        lines,
                        step.symbol(),
                        Optional.empty()));
            }
            if (lines.isPresent()) {
                return Optional.of(CodeRef.lines(commit, side, path.orElseThrow(), lines.get()));
            }
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    private static Optional<Draft> evidence(Proposal proposal, List<FindingView> views, AnnotationQuery query) {
        PendingEdit edit = proposal.edit();
        if (!edit.pr().equals(query.pr())) {
            return Optional.empty();
        }
        if (!(edit.payload() instanceof EditPayload.Text text) || text.anchors().isEmpty()) {
            return Optional.empty();
        }
        List<Anchor> referable = Drafts.referable(text.anchors(), Annotation.TARGETS_MAX);
        if (referable.isEmpty()) {
            return Optional.empty();
        }
        String finding = edit.finding().value();
        String title = edit.proposal()
                .map(PendingEdit.Proposed::rationale)
                .filter(r -> !r.isBlank())
                .or(() -> views.stream()
                        .filter(v -> v.key().equals(edit.finding()))
                        .map(v -> "Evidence for " + v.title())
                        .findFirst())
                .orElse("Evidence for a proposal");
        CommitSha made = Drafts.headOf(referable).orElse(query.head());
        try {
            return Optional.of(new Draft(
                    new Annotation(
                            "proposal-evidence:" + edit.id().value(),
                            AnnotationKind.PROPOSAL_EVIDENCE,
                            AnnotationSource.AGENT,
                            referable.stream()
                                    .map(a -> AnnotationTarget.of(a.ref().orElseThrow(), AnnotationTarget.Role.RELATED))
                                    .toList(),
                            Annotation.cut(title, Annotation.TITLE_MAX),
                            Optional.empty(),
                            proposal.stale()
                                    ? AnnotationStatus.of("stale", Tone.ATTENTION)
                                    : AnnotationStatus.of("proposed", Tone.ACCENT),
                            new AnnotationData.ProposalEvidence(
                                    edit.id().value(), proposal.kind().name().toLowerCase(Locale.ROOT)),
                            new AnnotationProvenance(
                                    edit.proposal().map(PendingEdit.Proposed::job),
                                    made,
                                    edit.createdAt(),
                                    by(edit.by()),
                                    outOfDate(made, query)),
                            AnnotationOwner.of("finding", finding)),
                    referable));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The finding's status in its own words, coloured by severity while it is open and done once closed. */
    static AnnotationStatus status(FindingView view) {
        Tone tone = switch (view.status()) {
            case FIXED, NOT_RELEVANT, VOIDED -> Tone.DONE;
            default -> tone(view.severity());
        };
        return AnnotationStatus.of(view.status().name(), tone);
    }

    static Tone tone(Severity severity) {
        return switch (severity) {
            case BLOCKER -> Tone.DANGER;
            case WARNING -> Tone.ATTENTION;
            case SUGGESTION -> Tone.ACCENT;
            case NIT -> Tone.NEUTRAL;
        };
    }

    private static AnnotationProvenance provenance(
            CommitSha made, Instant at, Optional<String> by, AnnotationQuery query) {
        return new AnnotationProvenance(Optional.empty(), made, at, by, outOfDate(made, query));
    }

    private static Optional<AnnotationProvenance.OutOfDate> outOfDate(CommitSha made, AnnotationQuery query) {
        return made.equals(query.head()) ? Optional.empty() : Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
    }

    private static Optional<String> by(String by) {
        return by.isBlank() ? Optional.empty() : Optional.of(Annotation.cut(by, AnnotationProvenance.BY_MAX));
    }
}
