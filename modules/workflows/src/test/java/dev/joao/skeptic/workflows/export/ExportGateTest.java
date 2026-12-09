package dev.joao.skeptic.workflows.export;

import static dev.joao.skeptic.workflows.export.ExportHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What stops an export before it starts: a linter that rejects the {@code human pass} entry (wave M2b review, W-1)
 * and a review of the PR that can still be resumed (W-3).
 */
class ExportGateTest {
    @TempDir
    Path temp;

    private ExportHarness h;
    private final StubContext context = new StubContext();

    private static final LinterProbe REJECTS = () ->
            new LinterProbe.HumanPass(LinterProbe.Support.REJECTED, "R020: unknown log entry kind 'human pass'", "abc");

    /** Stands in for the review handler: records the file as it found it. */
    private final class Review implements JobHandler {
        final List<String> seen = new CopyOnWriteArrayList<>();

        @Override
        public void handle(JobId job, String params, JobContext ctx) {
            seen.add(h.fileText());
        }

        @Override
        public boolean isDeterministic() {
            return false;
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        h = new ExportHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private List<String> events(JobId job) {
        return h.events.events().stream()
                .filter(e -> e.job().equals(job))
                .map(e -> e.type() + " " + e.summary())
                .toList();
    }

    @Test
    void aReviewRunsWithTheEditsPendingWhileTheLinterRejectsTheHumanPass() throws Exception {
        PendingEdit edit = h.severityOfW1();
        h.probe = REJECTS;
        byte[] before = Files.readAllBytes(h.target());
        Review review = new Review();
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(review.seen).containsExactly(new String(before, StandardCharsets.UTF_8));
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.rules.seen).isEmpty();
        assertThat(events(job))
                .singleElement()
                .asString()
                .startsWith("export-skipped 1 pending edit(s) stay pending: the linter does not accept the human pass")
                .contains("R020: unknown log entry kind 'human pass'");
    }

    @Test
    void theProbeIsNotAskedWithoutPendingEdits() throws Exception {
        int[] asked = {0};
        h.probe = () -> {
            asked[0]++;
            return REJECTS.humanPass();
        };
        Review review = new Review();

        h.exportBefore(review).handle(h.reviewJob(), "{}", context);
        h.handler().handle(h.exportJob(), "{}", context);

        assertThat(asked[0]).isZero();
        assertThat(review.seen).hasSize(1);
    }

    @Test
    void anExportJobEndsNeedsAttentionWhileTheLinterRejectsTheHumanPass() throws IOException {
        PendingEdit edit = h.severityOfW1();
        h.probe = REJECTS;
        byte[] before = Files.readAllBytes(h.target());
        JobId job = h.exportJob();

        assertThatThrownBy(() -> h.handler().handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason())
                            .startsWith(ExportHandler.LINTER_REJECTS_HUMAN_PASS + ": ")
                            .contains("R020");
                });
        assertThat(Files.readAllBytes(h.target())).isEqualTo(before);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(context.stages()).isEmpty();
    }

    @Test
    void anExportJobIsRefusedWhileAReviewOfThePrCanBeResumed() throws IOException {
        PendingEdit edit = h.severityOfW1();
        JobId stopped = h.stoppedReview(JobStatus.BUDGET_EXCEEDED);
        byte[] before = Files.readAllBytes(h.target());
        JobId job = h.exportJob();

        assertThatThrownBy(() -> h.handler().handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason())
                            .startsWith(ResumableReviews.CODE + ": review " + stopped.value())
                            .contains("BUDGET_EXCEEDED");
                });
        assertThat(Files.readAllBytes(h.target())).isEqualTo(before);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.rules.seen).isEmpty();
    }

    @Test
    void anInterruptedReviewWhoseResumeIsQueuedStillBlocksTheExport() throws IOException {
        h.severityOfW1();
        JobId stopped = h.stoppedReview(JobStatus.INTERRUPTED);
        h.jobs.computeIfPresent(stopped, (id, j) -> withStatus(j, JobStatus.QUEUED));

        assertThat(ResumableReviews.of(h.reviewRuns(), id -> java.util.Optional.ofNullable(h.jobs.get(id)))
                        .of(PR))
                .hasValueSatisfying(r -> assertThat(r.job()).isEqualTo(stopped));
    }

    @Test
    void aReviewThatCannotBeResumedAnyMoreDoesNotBlock() throws Exception {
        // Cancelled after its resume was queued, its run directory gone, or superseded by a newer review
        JobId cancelled = h.stoppedReview(JobStatus.INTERRUPTED);
        h.jobs.computeIfPresent(cancelled, (id, j) -> withStatus(j, JobStatus.CANCELLED));
        ResumableReviews resumable =
                ResumableReviews.of(h.reviewRuns(), id -> java.util.Optional.ofNullable(h.jobs.get(id)));
        assertThat(resumable.of(PR)).isEmpty();

        JobId gone = h.stoppedReview(JobStatus.BUDGET_EXCEEDED);
        assertThat(resumable.of(PR)).isPresent();
        Files.delete(h.runBase.resolve(gone.value()));
        assertThat(resumable.of(PR)).isEmpty();

        h.stoppedReview(JobStatus.BUDGET_EXCEEDED);
        h.stoppedReview(JobStatus.NEEDS_ATTENTION);
        assertThat(resumable.of(PR)).isEmpty();

        PendingEdit edit = h.severityOfW1();
        JobId job = h.exportJob();
        h.handler().handle(job, "{}", context);
        assertThat(h.state(edit)).isEqualTo("EXPORTED " + job.value());
    }

    @Test
    void aRunWhosePromotedFileWasSupersededIsNotResumable() throws Exception {
        // A row the start-up marked superseded before it also ended the run: still INTERRUPTED
        JobId superseded = h.stoppedReview(JobStatus.INTERRUPTED);
        h.db.jdbc()
                .sql("UPDATE review_run SET reason_code = 'PROMOTED_FILE_CHANGED', superseded_at = ? WHERE job_id = ?")
                .param(h.clock.instant().toString())
                .param(superseded.value())
                .update();

        assertThat(ResumableReviews.of(h.reviewRuns(), id -> java.util.Optional.ofNullable(h.jobs.get(id)))
                        .of(PR))
                .isEmpty();
    }

    @Test
    void theRefusalNamesTheWaysOnADismissIncluded() throws IOException {
        JobId stopped = h.stoppedReview(JobStatus.BUDGET_EXCEEDED);

        assertThat(ResumableReviews.of(h.reviewRuns(), id -> java.util.Optional.ofNullable(h.jobs.get(id)))
                        .of(PR))
                .hasValueSatisfying(r -> assertThat(r.reason())
                        .contains(stopped.value())
                        .contains("Resume that review")
                        .contains("dismiss it"));
    }

    @Test
    void aLapsedEditIsNamedInTheOutcome() throws Exception {
        // W-2: the review removed 101-W1 since the user changed its severity
        h.severityOfW1();
        String text = h.fileText();
        Files.writeString(
                h.target(),
                text.replaceAll("(?s)##### 101-W1.*?(?=\\n## )", "")
                        .replaceFirst("\\| 101-W1 \\| Open \\|", "| 101-W1 | Fixed |"));
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        assertThat(events(job))
                .last()
                .asString()
                .startsWith("export-outcome succeeded: NOTHING_PENDING: nothing to write. 1 edit(s) lapsed: 101-W1 is"
                        + " no longer in the Findings section");
    }

    private static dev.joao.skeptic.jobs.Job withStatus(dev.joao.skeptic.jobs.Job j, JobStatus status) {
        return new dev.joao.skeptic.jobs.Job(
                j.id(),
                j.type(),
                j.prNumber(),
                j.headSha(),
                j.params(),
                j.paramsHash(),
                status,
                j.priority(),
                j.attempt(),
                j.sessionId(),
                j.model(),
                j.effort(),
                j.cliVersion(),
                j.skillHash(),
                j.cost(),
                j.tokensIn(),
                j.tokensOut(),
                j.turns(),
                j.created(),
                j.started(),
                j.finished(),
                j.error());
    }
}
