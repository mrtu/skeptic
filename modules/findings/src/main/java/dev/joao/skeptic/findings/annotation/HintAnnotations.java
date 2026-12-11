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
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.internal.annotation.Drafts;
import dev.joao.skeptic.findings.internal.annotation.Drafts.Draft;
import dev.joao.skeptic.findings.internal.annotation.SqliteHints;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;

/**
 * The review's hints as annotations ({@code docs/design/code-refs-and-annotations.md} §3.5): {@code hint:<id>}, one
 * target, the hint's anchor at the head of the review that left it. A hint without an anchor, or of a kind the
 * annotation model does not list yet, is left out. The anchor carries the quoted text's hash, so it is resolved here
 * through {@link AnchorService}'s existing path. Read-only.
 */
public final class HintAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "hints";

    /** Where the hints come from: the PR's newest review that left any, in the order they were left. */
    public interface HintSource {
        /** The active hints of the PR's newest review job that left any. */
        List<StoredHint> hints(PrNumber pr);

        /** A token that changes whenever {@link #hints} may. */
        String version(PrNumber pr);
    }

    /** The merge-base a synced head of the PR had, for a BASE anchor of an older review. */
    @FunctionalInterface
    public interface MergeBases {
        Optional<CommitSha> of(PrNumber pr, CommitSha head);
    }

    /**
     * One stored hint.
     *
     * @param head the head of the review job that left it
     * @param kind the stored kind, as {@code submit_hint} took it
     * @param text untrusted
     */
    public record StoredHint(
            String id,
            JobId job,
            CommitSha head,
            String kind,
            String text,
            String state,
            Optional<HintAnchor> anchor) {}

    /** A hint's anchor as stored, with the SHA-256 of its quoted text. */
    public record HintAnchor(Side side, RepoPath path, LineRange lines, String quotedSha256) {}

    private final HintSource hints;
    private final MergeBases mergeBases;
    private final AnchorService anchors;

    public HintAnnotations(HintSource hints, MergeBases mergeBases, AnchorService anchors) {
        this.hints = hints;
        this.mergeBases = mergeBases;
        this.anchors = anchors;
    }

    /** Over the {@code hint} rows of the PR's review jobs in {@code skeptic.db}. */
    public static HintAnnotations sqlite(DataSource dataSource, MergeBases mergeBases, AnchorService anchors) {
        return new HintAnnotations(new SqliteHints(dataSource), mergeBases, anchors);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return Set.of(AnnotationKind.HINT);
    }

    /** A token that changes whenever what this provider serves for the PR may have. */
    public String version(PrNumber pr) {
        return hints.version(pr);
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        if (!query.wants(AnnotationKind.HINT, AnnotationSource.AGENT)) {
            return AnnotationBatch.ok(List.of());
        }
        List<Draft> drafts = new ArrayList<>();
        for (StoredHint hint : hints.hints(query.pr())) {
            draft(hint, query).ifPresent(drafts::add);
        }
        return AnnotationBatch.ok(Drafts.resolve(drafts, query, anchors));
    }

    private Optional<Draft> draft(StoredHint hint, AnnotationQuery query) {
        if (hint.anchor().isEmpty()) {
            return Optional.empty();
        }
        Optional<AnnotationData.Hint.HintKind> kind = kind(hint.kind());
        if (kind.isEmpty()) {
            return Optional.empty();
        }
        HintAnchor stored = hint.anchor().get();
        Optional<CommitSha> commit = stored.side() == Side.HEAD
                ? Optional.of(hint.head())
                : hint.head().equals(query.head())
                        ? Optional.of(query.mergeBase())
                        : mergeBases.of(query.pr(), hint.head());
        if (commit.isEmpty()) {
            return Optional.empty();
        }
        try {
            Anchor anchor = new Anchor(
                    commit.get(),
                    stored.path(),
                    stored.side(),
                    stored.lines(),
                    stored.quotedSha256(),
                    AnchorRole.PRIMARY,
                    false);
            Optional<CodeRef> ref = anchor.ref();
            if (ref.isEmpty()) {
                return Optional.empty();
            }
            String text = hint.text();
            boolean long_ = text.codePointCount(0, text.length()) > Annotation.TITLE_MAX;
            return Optional.of(new Draft(
                    new Annotation(
                            "hint:" + hint.id(),
                            AnnotationKind.HINT,
                            AnnotationSource.AGENT,
                            List.of(AnnotationTarget.of(ref.get(), AnnotationTarget.Role.PRIMARY)),
                            Annotation.cut(text, Annotation.TITLE_MAX),
                            long_ ? Optional.of(Annotation.cut(text, Annotation.EXCERPT_MAX)) : Optional.empty(),
                            AnnotationStatus.of(
                                    Annotation.cut(hint.state(), AnnotationStatus.STATE_MAX),
                                    AnnotationStatus.Tone.ACCENT),
                            new AnnotationData.Hint(kind.get()),
                            new AnnotationProvenance(
                                    Optional.of(hint.job()),
                                    hint.head(),
                                    Drafts.timeOf(hint.id()),
                                    Optional.empty(),
                                    hint.head().equals(query.head())
                                            ? Optional.empty()
                                            : Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED)),
                            AnnotationOwner.of("hint", "hint-" + hint.id())),
                    List.of(anchor)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Optional<AnnotationData.Hint.HintKind> kind(String stored) {
        try {
            return Optional.of(AnnotationData.Hint.HintKind.valueOf(stored.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
