package dev.joao.skeptic.workflows.annotation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ThreadAnnotationsTest {

    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha OLD = CommitSha.of("1".repeat(40));
    static final CommitSha SYNCED = CommitSha.of("2".repeat(40));
    static final CommitSha NEWER = CommitSha.of("3".repeat(40));
    static final CommitSha BASE = CommitSha.of("4".repeat(40));
    static final CommitSha GITHUB = CommitSha.of("5".repeat(40));
    static final CommitSha WRITTEN = CommitSha.of("6".repeat(40));
    static final Instant FIRST = Instant.parse("2026-12-10T10:00:00Z");
    static final Instant SECOND = Instant.parse("2026-12-11T10:00:00Z");
    static final RepoPath A = RepoPath.of("src/A.java");

    static ReviewThread thread(
            String id, Optional<RepoPath> path, Optional<Integer> line, boolean resolved, String body) {
        return new ReviewThread(id, path, line, resolved, List.of(new ThreadComment("bob", body, FIRST)));
    }

    /** A thread on line {@code line} of A with GitHub's position as the skill prints it since 2026-12-11. */
    static ReviewThread positioned(
            String id,
            int line,
            boolean resolved,
            Optional<Side> side,
            Optional<CommitSha> commit,
            Optional<CommitSha> original,
            Optional<Integer> originalLine,
            boolean outdated) {
        return new ReviewThread(
                id,
                Optional.of(A),
                Optional.of(line),
                resolved,
                List.of(new ThreadComment("bob", id, FIRST)),
                side,
                commit,
                original,
                originalLine,
                outdated);
    }

    static PrSnapshot snapshot(CommitSha head, Instant at, List<ReviewThread> threads) {
        PrContext context =
                new PrContext(PR, "t", "alice", "", "OPEN", "master", BASE, List.of(), List.of(), List.of(), threads);
        return new PrSnapshot(PR, "t", "alice", "u", "master", head, BASE, BASE, at, context);
    }

    static InMemoryPrSnapshots snapshots() {
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        snapshots.save(snapshot(OLD, FIRST, List.of(thread("thread-1", Optional.of(A), Optional.of(1), false, "old"))));
        snapshots.save(snapshot(
                SYNCED,
                SECOND,
                List.of(
                        thread("thread-1", Optional.of(A), Optional.of(12), false, "Is this <b>safe</b>?"),
                        positioned(
                                "thread-2",
                                3,
                                false,
                                Optional.of(Side.HEAD),
                                Optional.empty(),
                                Optional.empty(),
                                Optional.empty(),
                                true),
                        thread("thread-3", Optional.empty(), Optional.empty(), true, "On the whole PR"),
                        thread("thread-4", Optional.of(A), Optional.empty(), false, "On the file"),
                        positioned(
                                "thread-5",
                                7,
                                true,
                                Optional.of(Side.HEAD),
                                Optional.of(GITHUB),
                                Optional.of(WRITTEN),
                                Optional.of(5),
                                false),
                        positioned(
                                "thread-6",
                                9,
                                false,
                                Optional.of(Side.HEAD),
                                Optional.empty(),
                                Optional.of(WRITTEN),
                                Optional.of(4),
                                true),
                        positioned(
                                "thread-7",
                                8,
                                false,
                                Optional.of(Side.BASE),
                                Optional.of(GITHUB),
                                Optional.of(GITHUB),
                                Optional.of(8),
                                false),
                        positioned(
                                "thread-8",
                                2,
                                false,
                                Optional.of(Side.BASE),
                                Optional.empty(),
                                Optional.of(WRITTEN),
                                Optional.of(2),
                                true))));
        return snapshots;
    }

    static ThreadAnnotations provider() {
        return new ThreadAnnotations(snapshots());
    }

    static AnnotationQuery at(CommitSha head) {
        return AnnotationQuery.all(PR, head, BASE);
    }

    static Annotation item(List<Annotation> items, String thread) {
        return items.stream()
                .filter(a -> a.id().equals("github-thread:" + thread))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void threadsOfTheNewestSnapshotSitAtTheHeadTheyWereSyncedAtNeverTheRequestedOne() {
        List<Annotation> items = provider().annotations(at(NEWER)).items();

        assertThat(items)
                .extracting(Annotation::id)
                .as("threads on the PR or on a file without a line are left out")
                .containsExactly(
                        "github-thread:thread-1",
                        "github-thread:thread-2",
                        "github-thread:thread-5",
                        "github-thread:thread-6",
                        "github-thread:thread-7",
                        "github-thread:thread-8");
        Annotation first = items.get(0);
        assertThat(first.kind()).isEqualTo(AnnotationKind.GITHUB_THREAD);
        assertThat(first.source()).isEqualTo(AnnotationSource.GITHUB);
        assertThat(first.primary().ref())
                .as("a snapshot from before the skill printed the commit")
                .isEqualTo(CodeRef.lines(SYNCED, Side.HEAD, A, LineRange.line(12)));
        assertThat(first.primary().resolved())
                .as("the app carries it to the head")
                .isEmpty();
        assertThat(first.title()).isEqualTo("Is this <b>safe</b>?");
        assertThat(first.data()).isEqualTo(new AnnotationData.GithubThread(false, false, 1));
        assertThat(first.status().state()).isEqualTo("open");
        assertThat(first.owner().id()).isEqualTo("thread-1");
        assertThat(first.provenance())
                .isEqualTo(new AnnotationProvenance(
                        Optional.empty(),
                        SYNCED,
                        FIRST,
                        Optional.of("bob"),
                        Optional.of(AnnotationProvenance.OutOfDate.HEAD_CHANGED)));
    }

    @Test
    void aCurrentThreadSitsOnItsLineAtGitHubsCommit() {
        Annotation current = item(provider().annotations(at(SYNCED)).items(), "thread-5");

        assertThat(current.primary().ref()).isEqualTo(CodeRef.lines(GITHUB, Side.HEAD, A, LineRange.line(7)));
        assertThat(current.primary().resolved()).isEmpty();
        assertThat(current.status().state()).isEqualTo("resolved");
        assertThat(current.provenance().commit()).isEqualTo(GITHUB);
        assertThat(current.provenance().outOfDate()).as("at its own head").isEmpty();
    }

    @Test
    void anOutdatedThreadSitsOnItsOriginalLineAtTheCommitItWasWrittenOn() {
        Annotation outdated = item(provider().annotations(at(SYNCED)).items(), "thread-6");

        assertThat(outdated.primary().ref())
                .as("the app carries it from there to the head, MOVED or LOST")
                .isEqualTo(CodeRef.lines(WRITTEN, Side.HEAD, A, LineRange.line(4)));
        assertThat(outdated.primary().resolved()).isEmpty();
        assertThat(outdated.data()).isEqualTo(new AnnotationData.GithubThread(false, true, 1));
        assertThat(outdated.status().state()).isEqualTo("outdated");
        assertThat(outdated.provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
    }

    @Test
    void anOutdatedThreadWithoutTheCommitItWasWrittenOnIsNeverPlaced() {
        Annotation outdated = item(provider().annotations(at(SYNCED)).items(), "thread-2");

        assertThat(outdated.primary().resolved().orElseThrow().state()).isEqualTo(ResolvedRef.State.LOST);
        assertThat(outdated.status().state()).isEqualTo("outdated");
    }

    @Test
    void aBaseThreadSitsAtTheSnapshotsMergeBaseAndAnOutdatedOneIsNeverPlaced() {
        List<Annotation> items = provider().annotations(at(SYNCED)).items();

        Annotation base = item(items, "thread-7");
        assertThat(base.primary().ref())
                .as("GitHub's commit is a head, a BASE line is in the merge-base's blob")
                .isEqualTo(CodeRef.lines(BASE, Side.BASE, A, LineRange.line(8)));
        assertThat(base.primary().resolved()).isEmpty();
        assertThat(base.provenance().commit()).isEqualTo(SYNCED);

        assertThat(item(items, "thread-8").primary().resolved().orElseThrow().state())
                .isEqualTo(ResolvedRef.State.LOST);
    }

    @Test
    void noSnapshotOrAnotherKindHasNoThreadsAndTheVersionFollowsTheSync() {
        ThreadAnnotations provider = provider();

        assertThat(provider.annotations(AnnotationQuery.all(PrNumber.of(9), SYNCED, BASE))
                        .items())
                .isEmpty();
        assertThat(provider.annotations(at(SYNCED).withKinds(Set.of(AnnotationKind.HINT)))
                        .items())
                .isEmpty();
        assertThat(provider.version(PR)).isEqualTo(SYNCED.hex() + "@" + SECOND);
        assertThat(provider.version(PrNumber.of(9))).isEqualTo("none");
    }

    /** FIX-37's compatibility shims are gone (FIX-38): the snapshots are all the provider reads. */
    @Test
    void theSnapshotsAreTheOnlyWayToBuildIt() {
        assertThat(java.util.Arrays.stream(ThreadAnnotations.class.getConstructors())
                        .map(c -> List.of(c.getParameterTypes())))
                .containsExactly(List.of(dev.joao.skeptic.core.pr.PrSnapshots.class));
        assertThat(java.util.Arrays.stream(ThreadAnnotations.class.getMethods())
                        .filter(m -> java.lang.reflect.Modifier.isStatic(m.getModifiers())))
                .isEmpty();
    }
}
