package dev.joao.skeptic.workflows.explain;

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
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.explain.Explanation;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The explanation's stage notes as annotations ({@code docs/design/code-refs-and-annotations.md} §5.1, REF-4):
 * {@code stage-note:<explanation>:<story>:<order>}, one target at the explanation's head, the stage's symbol or, when
 * the note sits on a call ({@link Explanation.StageEdge}), that call at its site. Source AGENT, owner the explanation,
 * data the story and the note's reading order. Read from the PR's newest explanation that kept any story.
 *
 * <p>Notes take the explanation's {@code outOfDate} (§5.3): {@code HEAD_CHANGED} when it explains another head than the
 * one asked for, else {@code OVERLAY_CHANGED} when a module its stories touch has another overlay commit. They are
 * served dimmed ({@code stale}), never dropped or regenerated. Read-only: nothing here writes.
 */
public final class ExplainAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "explanation";

    private final Explanations explanations;
    private final ExplainOverlay overlay;

    public ExplainAnnotations(Explanations explanations, ExplainOverlay overlay) {
        this.explanations = explanations;
        this.overlay = overlay;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return Set.of(AnnotationKind.STAGE_NOTE);
    }

    /** A token that changes whenever what this provider serves for the PR at {@code head} may have. */
    public String version(PrNumber pr, CommitSha head) {
        Optional<Explanations.Stored> e = served(pr);
        if (e.isEmpty()) {
            return "none";
        }
        Explanations.Stored stored = e.get();
        StringBuilder out = new StringBuilder(stored.id())
                .append(':')
                .append(stored.status())
                .append(':')
                .append(stored.finishedAt().map(Object::toString).orElse(""));
        for (Explanations.ModuleCommit m : stored.overlay()) {
            String now;
            try {
                now = overlay.commitOf(m.module(), stored.head()).orElse("-");
            } catch (RuntimeException ex) {
                now = "?";
            }
            out.append(':').append(now);
        }
        return out.toString();
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        if (!query.wants(AnnotationKind.STAGE_NOTE, AnnotationSource.AGENT)) {
            return AnnotationBatch.ok(List.of());
        }
        Optional<Explanations.Stored> served = served(query.pr());
        if (served.isEmpty()) {
            return AnnotationBatch.empty(AnnotationBatch.State.NOT_RUN, "This PR has no explanation yet");
        }
        Explanations.Stored e = served.get();
        Optional<AnnotationProvenance.OutOfDate> outOfDate = outOfDate(e, query.head());
        List<Annotation> out = new ArrayList<>();
        for (Explanation.Story story : e.stories()) {
            int order = 0;
            for (Explanation.StageNote note : story.stageNotes()) {
                order++;
                annotation(e, story, note, order, outOfDate)
                        .filter(query::wantsPathsOf)
                        .ifPresent(out::add);
            }
        }
        return AnnotationBatch.ok(out);
    }

    /** The PR's newest explanation that kept a story. */
    private Optional<Explanations.Stored> served(PrNumber pr) {
        return explanations.of(pr).stream().filter(e -> !e.stories().isEmpty()).findFirst();
    }

    private Optional<AnnotationProvenance.OutOfDate> outOfDate(Explanations.Stored e, CommitSha head) {
        if (!e.head().equals(head)) {
            return Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
        }
        return OutOfDate.of(e, Optional.of(head), overlay).contains(OutOfDate.OVERLAY_CHANGED)
                ? Optional.of(AnnotationProvenance.OutOfDate.OVERLAY_CHANGED)
                : Optional.empty();
    }

    /** The stage's target at the explanation's head: its call when the note sits on one, else its symbol. */
    static CodeRef ref(CommitSha head, Explanation.StageNote note) {
        SymbolId symbol = SymbolId.of(note.symbol());
        if (note.edge().isEmpty()) {
            return CodeRef.symbol(head, Side.HEAD, symbol);
        }
        Explanation.StageEdge edge = note.edge().get();
        return CodeRef.call(
                head,
                Side.HEAD,
                symbol,
                SymbolId.of(edge.callee()),
                RepoPath.of(edge.path()),
                LineRange.line(edge.line()));
    }

    private static Optional<Annotation> annotation(
            Explanations.Stored e,
            Explanation.Story story,
            Explanation.StageNote note,
            int order,
            Optional<AnnotationProvenance.OutOfDate> outOfDate) {
        try {
            String text = note.note();
            boolean long_ = text.codePointCount(0, text.length()) > Annotation.TITLE_MAX;
            return Optional.of(new Annotation(
                    "stage-note:" + e.id() + ":" + story.story() + ":" + order,
                    AnnotationKind.STAGE_NOTE,
                    AnnotationSource.AGENT,
                    List.of(AnnotationTarget.of(ref(e.head(), note), AnnotationTarget.Role.PRIMARY)),
                    Annotation.cut(text, Annotation.TITLE_MAX),
                    long_ ? Optional.of(Annotation.cut(text, Annotation.EXCERPT_MAX)) : Optional.empty(),
                    outOfDate.isEmpty()
                            ? AnnotationStatus.of("current", AnnotationStatus.Tone.ACCENT)
                            : AnnotationStatus.of("stale", AnnotationStatus.Tone.NEUTRAL),
                    new AnnotationData.StageNote(story.story(), order),
                    new AnnotationProvenance(
                            e.job(), e.head(), e.finishedAt().orElse(e.requestedAt()), by(e.model()), outOfDate),
                    AnnotationOwner.of("explanation", e.id())));
        } catch (IllegalArgumentException ex) {
            // A key the model refuses (it cannot, as the tool checked it) is left out, never a failed page
            return Optional.empty();
        }
    }

    private static Optional<String> by(String model) {
        return model.isBlank() || model.codePointCount(0, model.length()) > AnnotationProvenance.BY_MAX
                ? Optional.empty()
                : Optional.of(model);
    }
}
