package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Disposition;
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
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.store.TestDatabase;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The Fable review of wave 4: what a job that promoted nothing submitted never reaches the findings store through a
 * later review's merge, neither its live drafts (F9-1) nor its dispositions (F9-4).
 */
class OtherJobsDraftsTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final RepoPath SVC = RepoPath.of("Svc.java");
    private static final FindingFileId B1 = new FindingFileId(PR, Severity.BLOCKER, 1);

    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("Svc.java", "class Svc {\n  int a;\n  int b;\n}\n"))
            .change("head", "base", Map.of("Svc.java", "class Svc {\n  int a;\n  long b;\n}\n"))
            .build());
    private final UlidGenerator ids = new UlidGenerator(new MutableClock());
    private final FindingsModule.Store store = FindingsModule.store(db.dataSource(), git, git, ids);
    private final FindingMerger merger = FindingsModule.merger(db.dataSource(), ids);
    private final ReviewScope cancelled = scope("01J00000000000000000000000");
    private final ReviewScope promoted = scope("01J00000000000000000000001");

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Test
    void aFindingPromotedWithoutASubmissionDoesNotInheritAnotherJobsLiveDraft() {
        // Review A submits B1 live with an anchor, flow and introduced, then ends without promoting: the draft stays
        // (a JVM death, or a store from before FIX-11)
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        assertThat(only(B1).anchors()).hasSize(1);

        // Review B promotes a file with B1 in it, but never submitted B1
        merger.mergeAndPersist(PR, file(B1), promoted.job());

        FindingView merged = only(B1);
        assertThat(merged.status()).isEqualTo(FindingStatus.OPEN);
        assertThat(merged.origin()).isEqualTo(FindingOrigin.FILE);
        assertThat(merged.title()).isEqualTo("from the file");
        assertThat(merged.anchors())
                .as("A's anchors were checked at A's head, not B's")
                .isEmpty();
        assertThat(merged.flow()).isEmpty();
        assertThat(merged.introduced()).as("nothing B said").isEmpty();
    }

    @Test
    void aFileOnlyFindingAnEarlierReviewMergedKeepsItsAnchors() {
        accept(promoted, submission(B1, Introduced.PRE_EXISTING, 1, "class Svc {"));
        merger.mergeAndPersist(PR, file(B1), promoted.job());
        FindingView first = only(B1);
        ReviewScope later = scope("01J00000000000000000000002");

        merger.mergeAndPersist(PR, file(B1), later.job());

        assertThat(only(B1).anchors()).isEqualTo(first.anchors());
        assertThat(only(B1).introduced()).contains(Introduced.PRE_EXISTING);
    }

    @Test
    void theDraftsOfAJobThatEndedWithoutPromotingAreNotListed() {
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));

        store.submissions().discardDrafts(cancelled.job());

        assertThat(store.query().findings(PR)).isEmpty();
        assertThat(db.jdbc()
                        .sql("SELECT COUNT(*) FROM finding_anchor")
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(db.jdbc()
                        .sql("SELECT COUNT(*) FROM finding_flow")
                        .query(Integer.class)
                        .single())
                .isZero();
        // The job's file can still be merged later, from its recorded submissions
        merger.mergeAndPersist(PR, file(B1), cancelled.job());
        assertThat(only(B1).anchors()).hasSize(1);
    }

    @Test
    void aDraftWithAPendingEditOutlivesItsJobsDiscard() {
        // Wave M3 review, F16-1: the user accepted the stopped review's draft, then dismissed the review. The accept
        // must still have its finding, or every export says NOTHING_PENDING with one edit waiting
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
        FindingKey key = only(B1).key();
        assertThat(edits.accept(key, text(), "joao")).isInstanceOf(EditOutcome.Recorded.class);

        assertThat(store.submissions().discardDrafts(cancelled.job())).isZero();

        assertThat(only(B1).anchors()).hasSize(1);
        assertThat(only(B1).flow()).hasSize(1);
        assertThat(edits.pending(PR))
                .singleElement()
                .satisfies(e -> assertThat(e.finding()).isEqualTo(key));
    }

    @Test
    void aDraftWhosePendingEditWasUndoneIsDiscarded() {
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
        EditOutcome severity = edits.changeSeverity(only(B1).key(), Severity.NIT, "joao");
        assertThat(severity).isInstanceOf(EditOutcome.Recorded.class);
        assertThat(edits.undo(((EditOutcome.Recorded) severity).edit().id(), "joao"))
                .isInstanceOf(EditOutcome.Recorded.class);

        assertThat(store.submissions().discardDrafts(cancelled.job())).isEqualTo(1);

        assertThat(store.query().findings(PR)).isEmpty();
    }

    @Test
    void anotherJobsSubmissionOfTheSameIdNeverTakesADraftWithAPendingEdit() {
        // Wave M3b review, N19-1: the user accepted the stopped review's B1, dismissed it and started a new review,
        // which submits its own B1. The accept stays on the finding the user saw, not on the new review's
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
        FindingKey kept = only(B1).key();
        assertThat(edits.accept(kept, text(), "joao")).isInstanceOf(EditOutcome.Recorded.class);
        store.submissions().discardDrafts(cancelled.job());

        ReviewScope next = scope("01J00000000000000000000005");
        FindingSubmission theNextReviews = new FindingSubmission(
                B1,
                B1.letter(),
                "the next review's",
                Introduced.PRE_EXISTING,
                List.of(new AnchorInput(Side.HEAD, SVC, LineRange.line(1), "class Svc {", AnchorRole.PRIMARY)),
                List.of());
        SubmissionResult result = store.submissions().submitFinding(next, theNextReviews);

        assertThat(result).isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(((SubmissionResult.Accepted) result).key()).isNotEqualTo(kept.value());
        FindingView usersDraft = store.query().findings(PR).stream()
                .filter(f -> f.key().equals(kept))
                .findFirst()
                .orElseThrow();
        assertThat(usersDraft.title()).isEqualTo("submitted");
        assertThat(usersDraft.fileId()).as("it gave up the id").isEmpty();
        assertThat(usersDraft.anchors())
                .singleElement()
                .satisfies(a -> assertThat(a.lines()).isEqualTo(LineRange.line(3)));
        assertThat(only(B1).title()).isEqualTo("the next review's");
        assertThat(only(B1).key()).isNotEqualTo(kept);
        assertThat(edits.pending(PR))
                .singleElement()
                .satisfies(e -> assertThat(e.finding()).isEqualTo(kept));
        assertThat(store.query().submissions(next.job())).hasSize(1);
    }

    @Test
    void theSameJobResubmittingItsDraftWithAPendingEditStillReshapesIt() {
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
        FindingKey key = only(B1).key();
        assertThat(edits.changeSeverity(key, Severity.NIT, "joao")).isInstanceOf(EditOutcome.Recorded.class);

        accept(cancelled, submission(B1, Introduced.PRE_EXISTING, 2, "  int a;"));

        assertThat(store.query().findings(PR)).singleElement().satisfies(f -> {
            assertThat(f.key()).isEqualTo(key);
            assertThat(f.anchors())
                    .singleElement()
                    .satisfies(a -> assertThat(a.lines()).isEqualTo(LineRange.line(2)));
        });
    }

    @Test
    void undoingTheLastPendingEditOfADraftWhoseJobsAllDiscardedDeletesIt() {
        // Wave M3b review, N19-2: the review is dismissed while the user's accept keeps its draft. Undoing the
        // accept leaves a draft no job holds, so it goes then: there is no later discard to remove it
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
        FindingKey key = only(B1).key();
        EditOutcome accepted = edits.accept(key, text(), "joao");
        EditOutcome severity = edits.changeSeverity(key, Severity.NIT, "joao");
        store.submissions().discardDrafts(cancelled.job());

        assertThat(edits.undo(((EditOutcome.Recorded) severity).edit().id(), "joao"))
                .isInstanceOf(EditOutcome.Recorded.class);
        assertThat(store.query().findings(PR)).as("the accept still holds it").hasSize(1);

        assertThat(edits.undo(((EditOutcome.Recorded) accepted).edit().id(), "joao"))
                .isInstanceOf(EditOutcome.Recorded.class);

        assertThat(store.query().findings(PR)).isEmpty();
        assertThat(db.jdbc()
                        .sql("SELECT COUNT(*) FROM finding_anchor")
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(db.jdbc()
                        .sql("SELECT COUNT(*) FROM finding_flow")
                        .query(Integer.class)
                        .single())
                .isZero();
        assertThat(edits.closed(PR)).hasSize(2);
    }

    @Test
    void undoingTheEditOfADraftAJobStillHoldsKeepsIt() {
        accept(cancelled, submission(B1, Introduced.INTRODUCED, 3, "  long b;"));
        PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
        EditOutcome accepted = edits.accept(only(B1).key(), text(), "joao");

        assertThat(edits.undo(((EditOutcome.Recorded) accepted).edit().id(), "joao"))
                .isInstanceOf(EditOutcome.Recorded.class);

        assertThat(store.query().findings(PR)).as("the job may still resume").hasSize(1);
    }

    private static FindingText text() {
        return new FindingText("accepted", "`Svc.java:3`", "b is long", Optional.of("it overflows"), "rule");
    }

    @Test
    void theLatestDispositionsAreThoseOfTheLatestMergedReview() {
        ReviewScope first = scope("01J00000000000000000000003");
        ReviewScope second = scope("01J00000000000000000000004");
        disposition(first, Disposition.FIXED);
        merger.mergeAndPersist(PR, file(), first.job());

        // The next review submits NOT_RELEVANT for B1, then is cancelled: nothing of it merges
        disposition(second, Disposition.NOT_RELEVANT);

        assertThat(store.query().latestDispositions(PR)).isEqualTo(Map.of(B1, Disposition.FIXED));

        merger.mergeAndPersist(PR, file(), second.job());
        assertThat(store.query().latestDispositions(PR)).isEqualTo(Map.of(B1, Disposition.NOT_RELEVANT));
    }

    @Test
    void aDispositionOfAJobThatNeverMergedIsNotLatest() {
        disposition(cancelled, Disposition.VOIDED);

        assertThat(store.query().latestDispositions(PR)).isEmpty();
    }

    private void disposition(ReviewScope scope, Disposition disposition) {
        assertThat(store.submissions().submitDisposition(scope, new DispositionSubmission(B1, disposition, "because")))
                .isInstanceOf(SubmissionResult.Accepted.class);
    }

    private ReviewScope scope(String job) {
        return new ReviewScope(JobId.of(job), PR, git.sha("base"), git.sha("head"), Set.of(B1));
    }

    private void accept(ReviewScope scope, FindingSubmission s) {
        assertThat(store.submissions().submitFinding(scope, s)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    private FindingView only(FindingFileId id) {
        return store.query().findings(PR).stream()
                .filter(f -> f.fileId().equals(Optional.of(id)))
                .findFirst()
                .orElseThrow();
    }

    private static FindingSubmission submission(FindingFileId id, Introduced introduced, int line, String quoted) {
        return new FindingSubmission(
                id,
                id.letter(),
                "submitted",
                introduced,
                List.of(new AnchorInput(Side.HEAD, SVC, LineRange.line(line), quoted, AnchorRole.PRIMARY)),
                List.of(new FlowStep(Optional.empty(), Optional.of(SVC), OptionalInt.of(line), "here", false)));
    }

    private static ReviewFileView file(FindingFileId... ids) {
        List<Finding> findings = java.util.Arrays.stream(ids)
                .map(id -> new Finding(
                        id,
                        id.letter(),
                        "from the file",
                        Optional.of("Svc.java:1"),
                        Optional.empty(),
                        Optional.of("Open"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty()))
                .toList();
        return new ReviewFileView(Optional.empty(), findings, List.of(), Optional.empty(), List.of());
    }
}
