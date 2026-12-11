package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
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
import dev.joao.skeptic.core.model.FindingFileId;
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
import dev.joao.skeptic.findings.testing.History;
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
 * The store and the merger over one database, as reconcile uses them (WF-2 requests 2 and 3): what the merge wrote
 * reads back, keeps the submitted anchors and leaves decided findings alone.
 */
class MergeThenQueryTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final RepoPath SVC = RepoPath.of("Svc.java");
    private static final FindingFileId W1 = new FindingFileId(PR, Severity.WARNING, 1);
    private static final FindingFileId W2 = new FindingFileId(PR, Severity.WARNING, 2);
    private static final FindingFileId B1 = new FindingFileId(PR, Severity.BLOCKER, 1);

    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("Svc.java", "class Svc {\n  int a;\n  int b;\n}\n"))
            .change("head", "base", Map.of("Svc.java", "class Svc {\n  int a;\n  long b;\n}\n"))
            .build());
    private final UlidGenerator ids = new UlidGenerator(new MutableClock());
    private final FindingsModule.Store store = FindingsModule.store(db.dataSource(), git, git, ids);
    private final FindingMerger merger = FindingsModule.merger(db.dataSource(), ids);
    private final ReviewScope scope =
            new ReviewScope(JobId.of("01J00000000000000000000000"), PR, git.sha("base"), git.sha("head"), Set.of());

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Test
    void findingsOfEveryMergeOriginReadBackWithTheirSubmittedAnchors() {
        FindingSubmission w1 = submission(W1, Introduced.INTRODUCED, 3, "  long b;");
        FindingSubmission b1 = submission(B1, Introduced.PRE_EXISTING, 1, "class Svc {");
        accept(w1);
        accept(b1);

        merger.mergeAndPersist(PR, file(W1, W2), scope.job());

        List<FindingView> all = store.query().findings(PR);
        assertThat(all).extracting(f -> f.fileId().orElseThrow()).containsExactlyInAnyOrder(W1, W2, B1);
        FindingView inBoth = byId(all, W1);
        assertThat(inBoth.origin()).isEqualTo(FindingOrigin.FILE);
        assertThat(inBoth.status()).isEqualTo(FindingStatus.OPEN);
        assertThat(inBoth.title()).isEqualTo("from the file");
        assertThat(inBoth.introduced()).contains(Introduced.INTRODUCED);
        assertThat(inBoth.anchors())
                .singleElement()
                .satisfies(a -> assertThat(a.lines()).isEqualTo(LineRange.line(3)));
        assertThat(inBoth.flow()).hasSize(1);
        FindingView fileOnly = byId(all, W2);
        assertThat(fileOnly.origin()).isEqualTo(FindingOrigin.FILE);
        assertThat(fileOnly.introduced()).isEmpty();
        assertThat(fileOnly.status()).isEqualTo(FindingStatus.OPEN);
        FindingView submittedOnly = byId(all, B1);
        assertThat(submittedOnly.origin()).isEqualTo(FindingOrigin.SUBMISSION);
        assertThat(submittedOnly.status()).isEqualTo(FindingStatus.DRAFT);
        assertThat(submittedOnly.anchors()).hasSize(1);
        assertThat(store.query().finding(inBoth.key())).contains(inBoth);
    }

    @Test
    void aReReviewKeepsKeysTakesStatusesFromTheFileAndAcceptsSubmissionsOfEarlierFindings() {
        accept(submission(W1, Introduced.INTRODUCED, 3, "  long b;"));
        merger.mergeAndPersist(PR, file(W1, W2), scope.job());
        FindingView before = byId(store.query().findings(PR), W1);
        History.seed(
                db.dataSource(),
                seeded -> seeded.sql("UPDATE finding SET status = 'FIXED' WHERE key = ?")
                        .param(before.key().value())
                        .update());

        ReviewScope next =
                new ReviewScope(JobId.of("01J00000000000000000000001"), PR, scope.base(), scope.head(), Set.of(W1, W2));
        // W2 came from the file only. The next review now submits it
        SubmissionResult w2 =
                store.submissions().submitFinding(next, submission(W2, Introduced.INTRODUCED, 3, "  long b;"));
        assertThat(w2).isInstanceOf(SubmissionResult.Accepted.class);
        merger.mergeAndPersist(PR, file(W1, W2), next.job());

        List<FindingView> after = store.query().findings(PR);
        assertThat(after).hasSize(2);
        assertThat(byId(after, W1).key()).isEqualTo(before.key());
        // The file still has W1 in Findings, so it is open again whatever the store said (wave M2b review, X-1)
        assertThat(byId(after, W1).status()).isEqualTo(FindingStatus.OPEN);
        assertThat(byId(after, W2).anchors()).hasSize(1);
        assertThat(byId(after, W2).introduced()).contains(Introduced.INTRODUCED);
        assertThat(store.query().submissions(next.job()))
                .extracting(FindingSubmission::id)
                .containsExactly(W2);
    }

    @Test
    void rowsWithMergeOriginNamesReadAsFileOrSubmission() {
        History.seed(
                db.dataSource(), seeded -> seeded.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, introduced,
                            origin, status)
                        VALUES ('01J00000000000000000000009', 101, '101-W3', 'W', 'WARNING', 't', NULL, ?, 'OPEN')
                        """).param("NOT_IN_FILE").update());

        assertThat(store.query().findings(PR)).singleElement().satisfies(f -> {
            assertThat(f.origin()).isEqualTo(FindingOrigin.SUBMISSION);
            assertThat(f.introduced()).isEmpty();
        });
        assertThat(SqliteFindings.origin("BOTH")).isEqualTo(FindingOrigin.FILE);
        assertThat(SqliteFindings.origin("FILE_ONLY")).isEqualTo(FindingOrigin.FILE);
        assertThat(SqliteFindings.origin("HUMAN")).isEqualTo(FindingOrigin.HUMAN);
    }

    private void accept(FindingSubmission s) {
        assertThat(store.submissions().submitFinding(scope, s)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    private static FindingView byId(List<FindingView> all, FindingFileId id) {
        return all.stream()
                .filter(f -> f.fileId().equals(Optional.of(id)))
                .findFirst()
                .orElseThrow();
    }

    private static FindingSubmission submission(FindingFileId id, Introduced introduced, int line, String quoted) {
        return new FindingSubmission(
                id,
                id.letter(),
                "from the agent",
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
                        Optional.of("Svc.java:3"),
                        Optional.empty(),
                        Optional.of("Open"),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty()))
                .toList();
        return new ReviewFileView(Optional.empty(), findings, List.of(), Optional.empty(), List.of());
    }
}
