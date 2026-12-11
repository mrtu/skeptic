package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.store.TestDatabase;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A review's submissions, its discard of its drafts and a carry forward's merge are in the findings' history. */
class SubmissionHistoryTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final RepoPath SVC = RepoPath.of("Svc.java");
    private static final FindingFileId W1 = new FindingFileId(PR, Severity.WARNING, 1);

    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("Svc.java", "class Svc {\n  int a;\n  int b;\n}\n"))
            .change("head", "base", Map.of("Svc.java", "class Svc {\n  int a;\n  long b;\n}\n"))
            .build());
    private final UlidGenerator ids = new UlidGenerator(new MutableClock());
    private final FindingsModule.Store store = FindingsModule.store(db.dataSource(), git, git, ids);
    private final ReviewScope review =
            new ReviewScope(JobId.of(ids.next()), PR, git.sha("base"), git.sha("head"), Set.of());

    @AfterEach
    void close() {
        db.close();
    }

    private List<FindingEvent> events(FindingKey key) {
        return FindingsModule.events(db.dataSource(), ids).of(key, Optional.empty(), 50);
    }

    private FindingKey submit(String title) {
        SubmissionResult result = store.submissions()
                .submitFinding(
                        review,
                        new FindingSubmission(
                                W1,
                                Severity.WARNING,
                                title,
                                Introduced.INTRODUCED,
                                List.of(new AnchorInput(
                                        Side.HEAD, SVC, LineRange.line(3), "  long b;", AnchorRole.PRIMARY)),
                                List.of()));
        return FindingKey.of(((SubmissionResult.Accepted) result).key());
    }

    @Test
    void aSubmissionCreatesADraftByTheReviewAtItsHead() {
        FindingKey key = submit("Narrowing");

        assertThat(events(key)).singleElement().satisfies(e -> {
            assertThat(e.operation()).isEqualTo(EventOperation.CREATED);
            assertThat(e.actor()).isEqualTo(Actor.reviewJob(review.job()));
            assertThat(e.head()).contains(git.sha("head"));
            assertThat(e.refs().job()).contains(review.job());
            assertThat(e.before()).isEmpty();
            assertThat(e.after()).hasValueSatisfying(s -> {
                assertThat(s.status()).isEqualTo(FindingStatus.DRAFT);
                assertThat(s.title()).isEqualTo("Narrowing");
                assertThat(s.anchor()).hasValueSatisfying(a -> {
                    assertThat(a.lines()).isEqualTo(LineRange.line(3));
                    assertThat(a.commit()).isEqualTo(git.sha("head"));
                });
            });
        });
    }

    @Test
    void aResubmissionThatReshapesTheDraftSaysSo() {
        FindingKey key = submit("Narrowing");

        submit("Narrowing of b");

        FindingEvent again = events(key).getFirst();
        assertThat(again.operation()).isEqualTo(EventOperation.MERGED);
        assertThat(again.reason()).contains("the agent submitted the draft again");
        assertThat(again.before().map(FindingSnapshot::title)).contains("Narrowing");
        assertThat(again.after().map(FindingSnapshot::title)).contains("Narrowing of b");
    }

    @Test
    void aDiscardedDraftIsGoneByTheReviewsDiscard() {
        FindingKey key = submit("Narrowing");

        assertThat(store.submissions().discardDrafts(review.job())).isEqualTo(1);

        FindingEvent discarded = events(key).getFirst();
        assertThat(discarded.operation()).isEqualTo(EventOperation.DRAFT_DISCARDED);
        assertThat(discarded.actor()).isEqualTo(Actor.reviewJob(review.job()));
        assertThat(discarded.before().map(FindingSnapshot::status)).contains(FindingStatus.DRAFT);
        assertThat(discarded.after()).isEmpty();
        assertThat(discarded.revertible()).isFalse();
    }

    @Test
    void aDiscardLeavesTheHistoryOfAFindingAReviewMergedAlone() {
        FindingKey key = submit("Narrowing");
        FindingsModule.merger(db.dataSource(), ids)
                .mergeAndPersist(PR, file(), review.job(), Actor.reviewJob(review.job()), EventOperation.MERGED);
        int before = events(key).size();

        assertThat(store.submissions().discardDrafts(review.job())).isZero();

        assertThat(events(key)).hasSize(before);
    }

    @Test
    void aDraftTheUserEditedGivesUpItsIdToAnotherJobsSubmissionAndSaysSo() {
        FindingKey users = submit("Narrowing");
        // The user's edit makes the draft theirs (F16-1)
        FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock())
                .changeSeverity(users, Severity.BLOCKER, "joao");
        ReviewScope other = new ReviewScope(JobId.of(ids.next()), PR, git.sha("base"), git.sha("head"), Set.of());

        store.submissions()
                .submitFinding(
                        other,
                        new FindingSubmission(
                                W1,
                                Severity.WARNING,
                                "Another",
                                Introduced.INTRODUCED,
                                List.of(new AnchorInput(
                                        Side.HEAD, SVC, LineRange.line(3), "  long b;", AnchorRole.PRIMARY)),
                                List.of()));

        FindingEvent gaveUp = events(users).getFirst();
        assertThat(gaveUp.actor()).isEqualTo(Actor.reviewJob(other.job()));
        assertThat(gaveUp.reason()).hasValueSatisfying(r -> assertThat(r).contains("gave up its id"));
        assertThat(gaveUp.before().flatMap(FindingSnapshot::fileId)).contains(W1);
        assertThat(gaveUp.after().flatMap(FindingSnapshot::fileId)).isEmpty();
    }

    private static ReviewFileView file() {
        return new ReviewFileView(
                Optional.empty(),
                List.of(new Finding(
                        W1,
                        Severity.WARNING,
                        "Narrowing",
                        Optional.of("Svc.java:3"),
                        Optional.empty(),
                        Optional.of("Open"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty())),
                List.of(),
                Optional.empty(),
                List.of());
    }

    @Test
    void aCarryForwardsMergeIsTheCarrysOwn() {
        FindingKey key = submit("Narrowing");
        JobId carry = JobId.of(ids.next());
        ReviewFileView file = new ReviewFileView(
                Optional.empty(),
                List.of(new Finding(
                        W1,
                        Severity.WARNING,
                        "Narrowing",
                        Optional.of("Svc.java:3"),
                        Optional.empty(),
                        Optional.of("Open"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty())),
                List.of(),
                Optional.empty(),
                List.of());

        FindingsModule.merger(db.dataSource(), ids)
                .mergeAndPersist(PR, file, carry, Actor.carryJob(carry), EventOperation.CARRIED_FORWARD);

        FindingEvent carried = events(key).getFirst();
        assertThat(carried.operation()).isEqualTo(EventOperation.CARRIED_FORWARD);
        assertThat(carried.actor()).isEqualTo(Actor.carryJob(carry));
        assertThat(carried.before().map(FindingSnapshot::status)).contains(FindingStatus.DRAFT);
        assertThat(carried.after().map(FindingSnapshot::status)).contains(FindingStatus.OPEN);
    }
}
