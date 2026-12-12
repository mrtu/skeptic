package dev.joao.skeptic.workflows.annotation;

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
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import javax.sql.DataSource;

/**
 * The GitHub review threads of the PR's newest snapshot as annotations ({@code
 * docs/design/code-refs-and-annotations.md} §3.5): {@code github-thread:<id>}, one lines target at the thread's own
 * commit, never the requested head, so the app carries it there through {@code LineMapper} and labels it moved,
 * changed or lost.
 *
 * <p>Where the target sits, from what sync kept of GitHub's position ({@link ReviewThread}):
 *
 * <ul>
 *   <li>A current thread: its line at GitHub's {@code commit}, else at the head the snapshot was synced at, which is
 *       what its line refers to in snapshots from before the skill printed the commit.
 *   <li>An outdated thread: its original line at the commit it was written on. Without that commit it is on a commit
 *       nobody recorded, so its target comes resolved {@code LOST}, never placed at a line it does not mean.
 *   <li>A BASE thread ({@code LEFT}): its line at the snapshot's merge-base. An outdated one is on the base of a diff
 *       nobody recorded, so it comes {@code LOST} too.
 * </ul>
 *
 * <p>A thread on the whole PR, or on a file without a line, has no lines and is left out: it stays on the threads
 * list. Read-only.
 */
public final class ThreadAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "threads";

    private final PrSnapshots snapshots;

    public ThreadAnnotations(PrSnapshots snapshots) {
        this.snapshots = snapshots;
    }

    /**
     * Over the snapshots, the positions ignored: REF-1's form, which read them from the stored script output. Kept
     * for callers outside this work package until they call {@link #ThreadAnnotations(PrSnapshots)}.
     */
    public ThreadAnnotations(PrSnapshots snapshots, BiFunction<PrNumber, CommitSha, ? extends Map<String, ?>> unused) {
        this(snapshots);
    }

    /**
     * Over the snapshots. The data source is no longer read: the snapshot keeps GitHub's commit and side (FIX-37).
     * Kept for the wiring until it calls the constructor.
     */
    public static ThreadAnnotations sqlite(PrSnapshots snapshots, DataSource dataSource) {
        return new ThreadAnnotations(snapshots);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return Set.of(AnnotationKind.GITHUB_THREAD);
    }

    /** A token that changes with each sync of the PR: its newest snapshot's head and time. */
    public String version(PrNumber pr) {
        return snapshots
                .latest(pr)
                .map(s -> s.head().hex() + "@" + s.syncedAt())
                .orElse("none");
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        Optional<PrSnapshot> latest = snapshots.latest(query.pr());
        if (latest.isEmpty() || !query.wants(AnnotationKind.GITHUB_THREAD, AnnotationSource.GITHUB)) {
            return AnnotationBatch.ok(List.of());
        }
        PrSnapshot snapshot = latest.get();
        List<Annotation> all = new ArrayList<>();
        for (ReviewThread thread : snapshot.context().threads()) {
            annotation(thread, snapshot, query).ifPresent(all::add);
        }
        return AnnotationBatch.ok(all.stream().filter(query::wants).toList());
    }

    /** Where a thread's target sits, and why it cannot be placed when it cannot. */
    private record Place(CommitSha commit, int line, Optional<String> unplaceable) {}

    private static Place place(ReviewThread thread, int line, PrSnapshot snapshot) {
        if (thread.side().orElse(Side.HEAD) == Side.BASE) {
            return new Place(
                    snapshot.mergeBase(),
                    line,
                    thread.outdated()
                            ? Optional.of("GitHub marks this thread outdated, and its line is on the base of a diff the"
                                    + " sync did not record")
                            : Optional.empty());
        }
        if (!thread.outdated()) {
            return new Place(thread.commit().orElse(snapshot.head()), line, Optional.empty());
        }
        return thread.originalCommit()
                .map(original -> new Place(original, thread.originalLine().orElse(line), Optional.<String>empty()))
                .orElseGet(() -> new Place(
                        snapshot.head(),
                        line,
                        Optional.of("GitHub marks this thread outdated, and the sync did not record the commit of its"
                                + " line")));
    }

    private static Optional<Annotation> annotation(ReviewThread thread, PrSnapshot snapshot, AnnotationQuery query) {
        if (thread.path().isEmpty()
                || thread.line().isEmpty()
                || thread.line().get() < 1
                || thread.comments().isEmpty()) {
            return Optional.empty();
        }
        Side side = thread.side().orElse(Side.HEAD);
        Place place = place(thread, thread.line().get(), snapshot);
        CommitSha commit = place.commit();
        boolean outdated = thread.outdated();
        ThreadComment first = thread.comments().getFirst();
        try {
            CodeRef ref = CodeRef.lines(commit, side, thread.path().get(), LineRange.line(place.line()));
            return Optional.of(new Annotation(
                    "github-thread:" + thread.id(),
                    AnnotationKind.GITHUB_THREAD,
                    AnnotationSource.GITHUB,
                    List.of(target(ref, place.unplaceable())),
                    Annotation.cut(first.body(), Annotation.TITLE_MAX),
                    Optional.empty(),
                    thread.resolved()
                            ? AnnotationStatus.of("resolved", Tone.DONE)
                            : AnnotationStatus.of(outdated ? "outdated" : "open", Tone.ATTENTION),
                    new AnnotationData.GithubThread(
                            thread.resolved(), outdated, thread.comments().size()),
                    new AnnotationProvenance(
                            Optional.empty(),
                            side == Side.HEAD ? commit : snapshot.head(),
                            first.createdAt(),
                            first.author().isBlank()
                                    ? Optional.empty()
                                    : Optional.of(Annotation.cut(first.author(), AnnotationProvenance.BY_MAX)),
                            outdated || !snapshot.head().equals(query.head())
                                    ? Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED)
                                    : Optional.empty()),
                    AnnotationOwner.of("thread", thread.id())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static AnnotationTarget target(CodeRef ref, Optional<String> unplaceable) {
        AnnotationTarget target = AnnotationTarget.of(ref, AnnotationTarget.Role.PRIMARY);
        return unplaceable
                .map(reason -> target.withResolved(ResolvedRef.unplaced(ResolvedRef.State.LOST, reason)))
                .orElse(target);
    }
}
