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
import dev.joao.skeptic.workflows.internal.sync.ThreadPositions;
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
 * commit, never the requested head, so the app carries it there.
 *
 * <p>The commit is GitHub's when the script printed it, else the head the snapshot was synced at, which is what a
 * thread's line refers to unless GitHub marks it outdated. An outdated thread without GitHub's commit is on a commit
 * nobody recorded, so its target comes resolved {@code LOST}, never placed at a line it does not mean. The side is
 * GitHub's when printed, else HEAD, and a BASE
 * line sits at that snapshot's merge-base. A thread on the whole PR, or on a file without a line, has no lines and is
 * left out: it stays on the threads list. Read-only.
 */
public final class ThreadAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "threads";

    private final PrSnapshots snapshots;
    private final BiFunction<PrNumber, CommitSha, Map<String, ThreadPosition>> positions;

    /** @param positions the threads' positions at a synced head, by thread id ({@link ThreadPositions#of}) */
    public ThreadAnnotations(
            PrSnapshots snapshots, BiFunction<PrNumber, CommitSha, Map<String, ThreadPosition>> positions) {
        this.snapshots = snapshots;
        this.positions = positions;
    }

    /** Over the snapshots, with the positions read from the snapshot JSON sync keeps in {@code skeptic.db}. */
    public static ThreadAnnotations sqlite(PrSnapshots snapshots, DataSource dataSource) {
        ThreadPositions positions = new ThreadPositions(dataSource);
        return new ThreadAnnotations(snapshots, positions::of);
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
        Map<String, ThreadPosition> recorded = positions.apply(snapshot.pr(), snapshot.head());
        List<Annotation> all = new ArrayList<>();
        for (ReviewThread thread : snapshot.context().threads()) {
            annotation(thread, snapshot, Optional.ofNullable(recorded.get(thread.id())), query)
                    .ifPresent(all::add);
        }
        return AnnotationBatch.ok(all.stream().filter(query::wants).toList());
    }

    private static Optional<Annotation> annotation(
            ReviewThread thread, PrSnapshot snapshot, Optional<ThreadPosition> position, AnnotationQuery query) {
        if (thread.path().isEmpty()
                || thread.line().isEmpty()
                || thread.line().get() < 1
                || thread.comments().isEmpty()) {
            return Optional.empty();
        }
        Side side = position.flatMap(ThreadPosition::side).orElse(Side.HEAD);
        CommitSha commit = position.flatMap(ThreadPosition::commit)
                .orElse(side == Side.HEAD ? snapshot.head() : snapshot.mergeBase());
        boolean outdated = position.map(ThreadPosition::outdated).orElse(false);
        ThreadComment first = thread.comments().getFirst();
        try {
            CodeRef ref = CodeRef.lines(
                    commit,
                    side,
                    thread.path().get(),
                    LineRange.line(thread.line().get()));
            return Optional.of(new Annotation(
                    "github-thread:" + thread.id(),
                    AnnotationKind.GITHUB_THREAD,
                    AnnotationSource.GITHUB,
                    List.of(target(
                            ref,
                            outdated && position.flatMap(ThreadPosition::commit).isEmpty())),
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

    private static AnnotationTarget target(CodeRef ref, boolean unplaceable) {
        AnnotationTarget target = AnnotationTarget.of(ref, AnnotationTarget.Role.PRIMARY);
        return unplaceable
                ? target.withResolved(ResolvedRef.unplaced(
                        ResolvedRef.State.LOST,
                        "GitHub marks this thread outdated, and the sync did not record the commit of its line"))
                : target;
    }
}
