package dev.joao.skeptic.findings.internal;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FlowStep;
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
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Tests for finding merger per DESIGN §7.7 merge table. */
class FindingMergerTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final FindingFileId W1 = new FindingFileId(PR, Severity.WARNING, 1);
    private static final FindingFileId B1 = new FindingFileId(PR, Severity.BLOCKER, 1);
    private static final FindingFileId S1 = new FindingFileId(PR, Severity.SUGGESTION, 1);
    private static final FindingFileId W2 = new FindingFileId(PR, Severity.WARNING, 2);

    private TestDatabase db;
    private FindingMerger merger;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(new ModuleSchema("findings", 1));
        var jdbc = db.jdbc();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.dataSource()));
        var ids = new UlidGenerator(new MutableClock());
        merger = new FindingMergerImpl(jdbc, tx, ids);
    }

    private int jobs;

    /** Stores the submissions for a new job, as the sink does, and merges that job. */
    private List<FindingMerger.MergedFinding> merge(
            PrNumber pr, ReviewFileView file, List<FindingSubmission> submissions) {
        JobId job = JobId.of("01J%023d".formatted(++jobs));
        int position = 0;
        for (FindingSubmission s : submissions) {
            db.jdbc()
                    .sql("""
                            INSERT INTO finding_submission (job_id, file_id, position, finding_key, submission_json,
                                head_sha, merge_base)
                            VALUES (?, ?, ?, 'unused', ?, ?, ?)
                            """)
                    .param(job.value())
                    .param(s.id().toString())
                    .param(++position)
                    .param(SubmissionJson.encode(s))
                    .param("a".repeat(40))
                    .param("b".repeat(40))
                    .update();
        }
        return merger.mergeAndPersist(pr, file, job);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void inFileAndSubmitted_fileTextWins_submissionAnchorsAndFlow() {
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "File title",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Submission title",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of(new FlowStep(
                        Optional.empty(), Optional.of(RepoPath.of("Svc.java")), OptionalInt.of(10), "here", false)));

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        FindingMerger.MergedFinding merged = results.get(0);
        assertThat(merged.fileId()).isEqualTo(W1);
        assertThat(merged.title()).isEqualTo("File title"); // File wins
        assertThat(merged.severity()).isEqualTo(Severity.WARNING); // File wins
        assertThat(merged.origin()).isEqualTo(FindingMerger.MergeOrigin.BOTH);
        assertThat(merged.anchors()).hasSize(1); // From submission
        assertThat(merged.flowStatus()).isEqualTo(FindingMerger.FlowStatus.SUBMITTED);
        assertThat(merged.flow()).hasSize(1); // From submission
        assertThat(merged.mismatches()).contains(FindingMerger.MismatchFlag.TITLE);
        assertThat(merged.key()).isNotNull();
    }

    @Test
    void titleMismatch_flagged() {
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Title from file",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Different title from agent",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).mismatches()).contains(FindingMerger.MismatchFlag.TITLE);
    }

    @Test
    void inFileAndSubmitted_severityMismatch() {
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Same title",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.BLOCKER, // Different severity
                "Same title",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).severity()).isEqualTo(Severity.WARNING); // File wins
        assertThat(results.get(0).mismatches()).contains(FindingMerger.MismatchFlag.SEVERITY);
    }

    @Test
    void primaryAnchorOutsideWhere_flagged() {
        // Where says line 10, but anchor is on line 20
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Finding",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD,
                        RepoPath.of("Svc.java"),
                        LineRange.line(20),
                        "code",
                        AnchorRole.PRIMARY)), // Line 20!
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).mismatches()).contains(FindingMerger.MismatchFlag.PRIMARY_ANCHOR_OUTSIDE_WHERE);
    }

    @Test
    void primaryAnchorInsideWhere_notFlagged() {
        // Where says line 10, anchor is on line 10
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Finding",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).mismatches()).doesNotContain(FindingMerger.MismatchFlag.PRIMARY_ANCHOR_OUTSIDE_WHERE);
    }

    @Test
    void whereRange_anchorOverlaps_notFlagged() {
        // Where says 10-20, anchor is 15-18
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Finding",
                Optional.of("Svc.java:10-20"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.of(15, 18), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).mismatches()).doesNotContain(FindingMerger.MismatchFlag.PRIMARY_ANCHOR_OUTSIDE_WHERE);
    }

    @Test
    void whereWithBackticks_parsed() {
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Finding",
                Optional.of("`Svc.java:10`"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission submission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(submission));

        assertThat(results).hasSize(1);
        assertThat(results.get(0).mismatches()).doesNotContain(FindingMerger.MismatchFlag.PRIMARY_ANCHOR_OUTSIDE_WHERE);
    }

    @Test
    void inFileOnly_noAnchors_flowAbsent_introducedUnknown() {
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "File only finding",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of());

        assertThat(results).hasSize(1);
        FindingMerger.MergedFinding merged = results.get(0);
        assertThat(merged.fileId()).isEqualTo(W1);
        assertThat(merged.origin()).isEqualTo(FindingMerger.MergeOrigin.FILE_ONLY);
        assertThat(merged.anchors()).isEmpty(); // No anchors yet
        assertThat(merged.flowStatus()).isEqualTo(FindingMerger.FlowStatus.ABSENT);
        assertThat(merged.flow()).isEmpty(); // Flow absent
        assertThat(merged.introduced()).isEmpty(); // Unknown
        assertThat(merged.mismatches()).isEmpty();
    }

    @Test
    void submittedOnly_draftNotInFile() {
        FindingSubmission submission = new FindingSubmission(
                S1,
                Severity.SUGGESTION,
                "New suggestion",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("New.java"), LineRange.line(5), "code", AnchorRole.PRIMARY)),
                List.of());

        ReviewFileView emptyFile =
                new ReviewFileView(Optional.empty(), List.of(), List.of(), Optional.empty(), List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, emptyFile, List.of(submission));

        assertThat(results).hasSize(1);
        FindingMerger.MergedFinding merged = results.get(0);
        assertThat(merged.fileId()).isEqualTo(S1);
        assertThat(merged.title()).isEqualTo("New suggestion");
        assertThat(merged.origin()).isEqualTo(FindingMerger.MergeOrigin.NOT_IN_FILE);
        assertThat(merged.flowStatus()).isEqualTo(FindingMerger.FlowStatus.SUBMITTED);
        assertThat(merged.anchors()).hasSize(1);
    }

    @Test
    void rereview_keepsStableKeys() {
        // First review
        FindingSubmission initialSubmission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Initial finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        ReviewFileView emptyFile =
                new ReviewFileView(Optional.empty(), List.of(), List.of(), Optional.empty(), List.of());

        List<FindingMerger.MergedFinding> firstResults = merge(PR, emptyFile, List.of(initialSubmission));

        assertThat(firstResults).hasSize(1);
        String firstKey = firstResults.get(0).key().value();

        // Re-review with same finding
        Finding fileFinding = new Finding(
                W1,
                Severity.WARNING,
                "Initial finding",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView fileWithFinding =
                new ReviewFileView(Optional.empty(), List.of(fileFinding), List.of(), Optional.empty(), List.of());

        FindingSubmission rereviewSubmission = new FindingSubmission(
                W1,
                Severity.WARNING,
                "Initial finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> rereviewResults = merge(PR, fileWithFinding, List.of(rereviewSubmission));

        assertThat(rereviewResults).hasSize(1);
        assertThat(rereviewResults.get(0).key().value()).isEqualTo(firstKey); // Same key!
    }

    @Test
    void differentPrSameFileId_differentKeys() {
        PrNumber pr1 = PrNumber.of(101);
        PrNumber pr2 = PrNumber.of(102);

        FindingSubmission submission1 = new FindingSubmission(
                new FindingFileId(pr1, Severity.WARNING, 1),
                Severity.WARNING,
                "Finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        FindingSubmission submission2 = new FindingSubmission(
                new FindingFileId(pr2, Severity.WARNING, 1),
                Severity.WARNING,
                "Finding",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("Svc.java"), LineRange.line(10), "code", AnchorRole.PRIMARY)),
                List.of());

        ReviewFileView emptyFile =
                new ReviewFileView(Optional.empty(), List.of(), List.of(), Optional.empty(), List.of());

        List<FindingMerger.MergedFinding> results1 = merge(pr1, emptyFile, List.of(submission1));
        List<FindingMerger.MergedFinding> results2 = merge(pr2, emptyFile, List.of(submission2));

        assertThat(results1.get(0).key()).isNotEqualTo(results2.get(0).key()); // Different keys
    }

    @Test
    void order_fileOrderThenSubmissionOrder() {
        Finding file1 = new Finding(
                W1,
                Severity.WARNING,
                "First in file",
                Optional.of("Svc.java:10"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        Finding file2 = new Finding(
                B1,
                Severity.BLOCKER,
                "Second in file",
                Optional.of("Svc.java:20"),
                Optional.of(LocalDate.of(2026, 1, 10)),
                Optional.of("Open"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());

        ReviewFileView file =
                new ReviewFileView(Optional.empty(), List.of(file1, file2), List.of(), Optional.empty(), List.of());

        FindingSubmission sub1 = new FindingSubmission(
                S1,
                Severity.SUGGESTION,
                "First submitted",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("New.java"), LineRange.line(5), "code", AnchorRole.PRIMARY)),
                List.of());

        FindingSubmission sub2 = new FindingSubmission(
                W2,
                Severity.WARNING,
                "Second submitted",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD, RepoPath.of("New.java"), LineRange.line(6), "code", AnchorRole.PRIMARY)),
                List.of());

        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of(sub1, sub2));

        assertThat(results).hasSize(4);
        // File order first
        assertThat(results.get(0).fileId()).isEqualTo(W1);
        assertThat(results.get(1).fileId()).isEqualTo(B1);
        // Then submission order
        assertThat(results.get(2).fileId()).isEqualTo(S1);
        assertThat(results.get(3).fileId()).isEqualTo(W2);
    }

    @Test
    void parseRealReviewFile() throws Exception {
        Path fixturePath = Path.of("fixtures/review-files/NO-ISSUE_pr_101_review.md");
        if (!Files.exists(fixturePath)) {
            return; // Skip if fixture not available
        }

        ReviewFileParser parser = ReviewFileParser.create();
        ReviewFileView file = parser.parse(fixturePath).file().orElseThrow().buildView();

        assertThat(file.findings()).isNotEmpty();

        // Merge with empty submissions
        List<FindingMerger.MergedFinding> results = merge(PR, file, List.of());

        assertThat(results).hasSameSizeAs(file.findings());
        assertThat(results).allMatch(m -> m.origin() == FindingMerger.MergeOrigin.FILE_ONLY);
        assertThat(results).allMatch(m -> m.flowStatus() == FindingMerger.FlowStatus.ABSENT);
    }
}
