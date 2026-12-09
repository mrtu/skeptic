package dev.joao.skeptic.workflows.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A new review exports the pending edits only once its own checks passed (wave M2c review, F13-5): a review that
 * ends before it records a run leaves the file and the edits as they were, so a stopped review of the PR can still
 * resume over the file it read. And the review's outcome carries its export's (F13-2). The real review handler, with
 * fake-claude.
 */
class ExportAfterChecksTest {
    @TempDir
    Path temp;

    private ExportHarness h;

    @BeforeEach
    void setUp() throws IOException {
        h = new ExportHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private String outcomeEvent(JobId job) {
        return h.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals("review-outcome"))
                .map(JobEvent::summary)
                .reduce((a, b) -> b)
                .orElseThrow();
    }

    @Test
    void aReviewWithNoBudgetLeftExportsNothing() throws Exception {
        PendingEdit edit = h.severityOfW1();
        byte[] before = Files.readAllBytes(h.target());
        JobId review = h.reviewJob();
        StubContext context = new StubContext();
        context.budget = BigDecimal.ZERO;

        assertThatThrownBy(() -> h.exportBefore(h.reviewHandler()).handle(review, "{}", context))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().status()).isEqualTo(JobStatus.BUDGET_EXCEEDED));

        assertThat(h.target()).hasBinaryContent(before);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.events.types(review)).doesNotContain("export-started", "export-outcome");
        assertThat(h.reviewRuns().find(review)).isEmpty();
    }

    @Test
    void aReviewWithNoSnapshotExportsNothing() throws Exception {
        PendingEdit edit = h.severityOfW1();
        byte[] before = Files.readAllBytes(h.target());
        JobId review = h.reviewJobAt(ExportHarness.MERGE_BASE);

        assertThatThrownBy(() -> h.exportBefore(h.reviewHandler()).handle(review, "{}", new StubContext()))
                .isInstanceOfSatisfying(
                        JobOutcomeException.class,
                        e -> assertThat(e.outcome().reason()).startsWith("NO_SNAPSHOT"));

        assertThat(h.target()).hasBinaryContent(before);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
    }

    @Test
    void theReviewsOutcomeCarriesItsExportsOutcome() throws Exception {
        PendingEdit edit = h.severityOfW1();
        JobId review = h.reviewJob();

        h.exportBefore(h.reviewHandler()).handle(review, "{}", new StubContext());

        assertThat(h.state(edit)).isEqualTo("EXPORTED " + review.value());
        assertThat(outcomeEvent(review))
                .startsWith("succeeded")
                .contains("export before the review: succeeded: EXPORTED: ");
    }

    @Test
    void aLapseInTheReviewsOwnExportIsInTheReviewsOutcome() throws Exception {
        PendingEdit edit = h.severityOfW1();
        // A re-review fixed 101-W1 and removed it from the Findings section while the edit waited
        h.closeW1InTheFile();
        JobId review = h.reviewJob();

        h.exportBefore(h.reviewHandler()).handle(review, "{}", new StubContext());

        assertThat(h.state(edit)).isEqualTo("REPLACED -");
        assertThat(outcomeEvent(review)).contains("export before the review: ").contains("lapsed");
    }

    @Test
    void anExportThatFailsTheLintEndsTheReviewBeforeClaudeStartsWithItsOutcome() throws Exception {
        PendingEdit edit = h.severityOfW1();
        h.lint = (file, pr, version, prev) -> prev.isEmpty()
                ? LintResult.passed("ok")
                : LintResult.failed(List.of(LintViolation.of("R022", "no row for 101-W1")), "R022");
        JobId review = h.reviewJob();

        assertThatThrownBy(() -> h.exportBefore(h.reviewHandler()).handle(review, "{}", new StubContext()))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason()).startsWith("EXPORT_LINT_FAILED: ");
                });

        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.reviewRuns().find(review)).isEmpty();
        assertThat(h.runBase.resolve(review.value())).doesNotExist();
        assertThat(outcomeEvent(review)).startsWith("needs-attention: EXPORT_LINT_FAILED: ");
    }
}
