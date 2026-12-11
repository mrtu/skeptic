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
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.sync.ThreadPositionsTest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class ThreadAnnotationsTest {

    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha OLD = CommitSha.of("1".repeat(40));
    static final CommitSha SYNCED = CommitSha.of("2".repeat(40));
    static final CommitSha NEWER = CommitSha.of("3".repeat(40));
    static final CommitSha BASE = CommitSha.of("4".repeat(40));
    static final CommitSha GITHUB = CommitSha.of("5".repeat(40));
    static final Instant FIRST = Instant.parse("2026-12-10T10:00:00Z");
    static final Instant SECOND = Instant.parse("2026-12-11T10:00:00Z");
    static final RepoPath A = RepoPath.of("src/A.java");

    static ReviewThread thread(
            String id, Optional<RepoPath> path, Optional<Integer> line, boolean resolved, String body) {
        return new ReviewThread(id, path, line, resolved, List.of(new ThreadComment("bob", body, FIRST)));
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
                        thread("thread-2", Optional.of(A), Optional.of(3), false, "Outdated"),
                        thread("thread-3", Optional.empty(), Optional.empty(), true, "On the whole PR"),
                        thread("thread-4", Optional.of(A), Optional.empty(), false, "On the file"),
                        thread("thread-5", Optional.of(A), Optional.of(7), true, "Recorded"))));
        return snapshots;
    }

    static ThreadAnnotations provider() {
        Map<String, ThreadPosition> recorded = Map.of(
                "thread-2", new ThreadPosition("thread-2", true, Optional.empty(), Optional.empty()),
                "thread-5", new ThreadPosition("thread-5", false, Optional.of(GITHUB), Optional.of(Side.BASE)));
        return new ThreadAnnotations(snapshots(), (pr, head) -> head.equals(SYNCED) ? recorded : Map.of());
    }

    static AnnotationQuery at(CommitSha head) {
        return AnnotationQuery.all(PR, head, BASE);
    }

    @Test
    void threadsOfTheNewestSnapshotSitAtTheHeadTheyWereSyncedAtNeverTheRequestedOne() {
        List<Annotation> items = provider().annotations(at(NEWER)).items();

        assertThat(items)
                .extracting(Annotation::id)
                .as("threads on the PR or on a file without a line are left out")
                .containsExactly("github-thread:thread-1", "github-thread:thread-2", "github-thread:thread-5");
        Annotation first = items.get(0);
        assertThat(first.kind()).isEqualTo(AnnotationKind.GITHUB_THREAD);
        assertThat(first.source()).isEqualTo(AnnotationSource.GITHUB);
        assertThat(first.primary().ref()).isEqualTo(CodeRef.lines(SYNCED, Side.HEAD, A, LineRange.line(12)));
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
    void recordedPositionsGiveOutdatedAndGitHubsOwnCommitAndSide() {
        List<Annotation> items = provider().annotations(at(SYNCED)).items();

        Annotation outdated = items.get(1);
        assertThat(outdated.data()).isEqualTo(new AnnotationData.GithubThread(false, true, 1));
        assertThat(outdated.status().state()).isEqualTo("outdated");
        assertThat(outdated.provenance().outOfDate()).contains(AnnotationProvenance.OutOfDate.HEAD_CHANGED);
        assertThat(outdated.primary().resolved().orElseThrow().state())
                .as("an outdated line on a commit nobody recorded is never placed")
                .isEqualTo(ResolvedRef.State.LOST);
        assertThat(items.get(2).primary().resolved())
                .as("GitHub's commit is known")
                .isEmpty();

        Annotation recorded = items.get(2);
        assertThat(recorded.primary().ref()).isEqualTo(CodeRef.lines(GITHUB, Side.BASE, A, LineRange.line(7)));
        assertThat(recorded.status().state()).isEqualTo("resolved");
        assertThat(recorded.provenance().commit())
                .as("the head it was synced at")
                .isEqualTo(SYNCED);
        assertThat(items.get(0).provenance().outOfDate()).as("at its own head").isEmpty();
    }

    @Test
    void aBaseSideWithoutGitHubsCommitSitsAtTheSnapshotsMergeBase() {
        Map<String, ThreadPosition> recorded =
                Map.of("thread-1", new ThreadPosition("thread-1", false, Optional.empty(), Optional.of(Side.BASE)));
        ThreadAnnotations provider = new ThreadAnnotations(snapshots(), (pr, head) -> recorded);

        assertThat(provider.annotations(at(SYNCED)).items().getFirst().primary().ref())
                .isEqualTo(CodeRef.lines(BASE, Side.BASE, A, LineRange.line(12)));
    }

    @Test
    void readsThePositionsFromTheSnapshotJsonSyncKeeps() {
        try (TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA)) {
            ThreadPositionsTest.sync(
                    JdbcClient.create(db.dataSource()),
                    "01JF0000000000000000000JA1",
                    PR,
                    SYNCED,
                    "{\"review_threads\": [{}, {\"outdated\": true}]}");
            List<Annotation> items = ThreadAnnotations.sqlite(snapshots(), db.dataSource())
                    .annotations(at(SYNCED))
                    .items();

            assertThat(items.get(1).data()).isEqualTo(new AnnotationData.GithubThread(false, true, 1));
        }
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
}
