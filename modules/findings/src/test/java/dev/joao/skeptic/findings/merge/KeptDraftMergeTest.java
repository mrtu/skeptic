package dev.joao.skeptic.findings.merge;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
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
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdit;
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
 * Wave UXa review, F22-1: a file finding of the same id never takes a draft the user edited at the merge, as the
 * submission sink already refuses (wave M3b review, N19-1).
 */
class KeptDraftMergeTest {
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
    private final FindingMerger merger = FindingsModule.merger(db.dataSource(), ids);
    private final PendingEdits edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, new MutableClock());
    private final ReviewScope stopped = scope("01J00000000000000000000000");
    private final ReviewScope next = scope("01J00000000000000000000001");

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Test
    void aFileFindingOfTheSameIdNeverTakesADraftTheUserEdited() {
        // A review stops with drafts. The user accepts W1 and makes it a Blocker, dismisses the review and starts a
        // new one, whose file has its own W1 and whose submit_finding of it was skipped
        accept(stopped, submission(W1));
        FindingKey kept = only(W1).key();
        PendingEdit accepted = recorded(edits.accept(kept, text(), "joao"));
        PendingEdit severity = recorded(edits.changeSeverity(kept, Severity.BLOCKER, "joao"));
        store.submissions().discardDrafts(stopped.job());

        merger.mergeAndPersist(PR, file(W1), next.job());

        FindingView merged = only(W1);
        assertThat(merged.key())
                .as("the new review's W1 is a finding of its own")
                .isNotEqualTo(kept);
        assertThat(merged.title()).isEqualTo("from the file");
        assertThat(merged.status()).isEqualTo(FindingStatus.OPEN);
        FindingView usersDraft = byKey(kept);
        assertThat(usersDraft.fileId()).as("the user's draft gave up the id").isEmpty();
        assertThat(usersDraft.title()).isEqualTo("submitted");
        assertThat(usersDraft.status()).isEqualTo(FindingStatus.DRAFT);
        assertThat(usersDraft.anchors()).hasSize(1);
        // The edits stay on the finding the user saw, so an export never writes them on the new review's W1
        assertThat(edits.pending(PR))
                .extracting(PendingEdit::id, PendingEdit::finding)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(accepted.id(), kept),
                        org.assertj.core.groups.Tuple.tuple(severity.id(), kept));
    }

    @Test
    void theSameJobMergingItsOwnEditedDraftStillTakesIt() {
        // The job that submitted the draft promotes its file: the row is its own finding
        accept(stopped, submission(W1));
        FindingKey key = only(W1).key();
        recorded(edits.changeSeverity(key, Severity.BLOCKER, "joao"));

        merger.mergeAndPersist(PR, file(W1), stopped.job());

        assertThat(only(W1).key()).isEqualTo(key);
        assertThat(store.query().findings(PR)).hasSize(1);
    }

    @Test
    void aDraftWithNoPendingEditIsStillTakenByTheFile() {
        // Without an edit nothing of the user's is at stake: the row is reused as before (F9-1 clears what the other
        // job checked)
        accept(stopped, submission(W1));
        FindingKey key = only(W1).key();

        merger.mergeAndPersist(PR, file(W1), next.job());

        assertThat(only(W1).key()).isEqualTo(key);
        assertThat(only(W1).anchors()).isEmpty();
    }

    private ReviewScope scope(String job) {
        return new ReviewScope(JobId.of(job), PR, git.sha("base"), git.sha("head"), Set.of(W1));
    }

    private void accept(ReviewScope scope, FindingSubmission s) {
        assertThat(store.submissions().submitFinding(scope, s)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    private static PendingEdit recorded(EditOutcome outcome) {
        assertThat(outcome).isInstanceOf(EditOutcome.Recorded.class);
        return ((EditOutcome.Recorded) outcome).edit();
    }

    private FindingView only(FindingFileId id) {
        return store.query().findings(PR).stream()
                .filter(f -> f.fileId().equals(Optional.of(id)))
                .findFirst()
                .orElseThrow();
    }

    private FindingView byKey(FindingKey key) {
        return store.query().findings(PR).stream()
                .filter(f -> f.key().equals(key))
                .findFirst()
                .orElseThrow();
    }

    private static FindingText text() {
        return new FindingText("accepted", "`Svc.java:3`", "b is long", Optional.of("it overflows"), "rule");
    }

    private static FindingSubmission submission(FindingFileId id) {
        return new FindingSubmission(
                id,
                id.letter(),
                "submitted",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(Side.HEAD, SVC, LineRange.line(3), "  long b;", AnchorRole.PRIMARY)),
                List.of(new FlowStep(Optional.empty(), Optional.of(SVC), OptionalInt.of(3), "here", false)));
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
