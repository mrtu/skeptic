package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MODEL;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.FindingText;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a review left when it never ran again: the live drafts of a review cancelled while queued (wave M2b review,
 * N12-1), and the processes of a run the JVM died under, swept at start-up (N12-2).
 */
class ReviewLeftoversTest {
    private static final FindingFileId W9 = FindingFileId.parse("101-W9").orElseThrow();

    @TempDir
    Path temp;

    private ReviewHarness h;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private void draft(JobId job) {
        FindingSubmission s = new FindingSubmission(
                W9,
                Severity.WARNING,
                "A draft no file has",
                Introduced.INTRODUCED,
                List.of(new AnchorInput(
                        Side.HEAD,
                        RepoPath.of("scripts/build.sh"),
                        LineRange.of(3, 3),
                        "echo \"Building...\"",
                        AnchorRole.PRIMARY)),
                List.of());
        ReviewScope scope = new ReviewScope(job, PR, MERGE_BASE, HEAD, Set.of());
        assertThat(h.submissions.submitFinding(scope, s)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    private boolean hasDraft() {
        return h.findings.query().findings(PR).stream().anyMatch(f -> f.fileId().equals(Optional.of(W9)));
    }

    private void started(ReviewRunRepository repository, JobId job) {
        repository.start(
                job,
                PR,
                HEAD,
                MERGE_BASE,
                h.runDir(job),
                Optional.empty(),
                Optional.empty(),
                MODEL,
                "high",
                h.clock.instant());
    }

    @Test
    void aReviewCancelledWhileQueuedDiscardsItsLiveDrafts() throws Exception {
        JobId job = h.job();
        draft(job);
        assertThat(hasDraft()).isTrue();

        h.handler().abandoned(job);

        assertThat(hasDraft()).isFalse();
        assertThat(h.findings.query().submissions(job)).hasSize(1);
    }

    @Test
    void aReviewWhosePromotedFileWasNotMergedKeepsItsDraftsForTheReMerge() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId job = h.job();
        started(repository, job);
        draft(job);
        repository.recordPromotion(job, h.target(), "abc");

        h.handler().abandoned(job);

        assertThat(hasDraft()).isTrue();
    }

    @Test
    void theStartUpSweepsTheRunRootOfEachRunItMarksInterrupted() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId left = h.job();
        started(repository, left);
        JobId alsoLeft = h.job();
        started(repository, alsoLeft);
        JobId done = h.job();
        started(repository, done);
        repository.finish(done, ReviewOutcome.succeeded(), h.clock.instant());
        ReviewHandler handler = h.handler();
        List<Path> swept = new ArrayList<>();
        handler.sweepWith(root -> {
            swept.add(root);
            return 0;
        });

        assertThat(handler.markInterruptedRuns()).isEqualTo(2);

        assertThat(swept).containsExactly(h.runDir(left), h.runDir(alsoLeft));
        swept.clear();
        handler.markInterruptedRuns();
        assertThat(swept).isEmpty();
    }

    @Test
    void aSweepThatFailsDoesNotStopTheStartUp() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId left = h.job();
        started(repository, left);
        ReviewHandler handler = h.handler();
        handler.sweepWith(root -> {
            throw new IllegalStateException("ps failed");
        });

        assertThat(handler.markInterruptedRuns()).isEqualTo(1);
    }

    @Test
    void theRealSweepRunsOnARunRootThatIsGone() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        started(repository, h.job());

        // No seam: RunLeftovers itself, on a run root that was never made, finds nothing to kill
        assertThat(h.handler().markInterruptedRuns()).isEqualTo(1);
    }

    @Test
    void aNewReviewStartedInPlaceOfAResumeDiscardsTheStoppedRunsDrafts() throws Exception {
        // Wave M2a review, F11-1, first path: the stopped run can no longer be resumed over the new review's file
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId stopped = h.job();
        started(repository, stopped);
        draft(stopped);
        repository.finish(
                stopped,
                ReviewOutcome.of(dev.joao.skeptic.core.job.JobStatus.BUDGET_EXCEEDED, "BUDGET", "cap"),
                h.clock.instant());
        assertThat(hasDraft()).isTrue();

        JobId next = h.job();
        h.handler().review(next, new ReviewContext());

        assertThat(hasDraft()).isFalse();
        assertThat(h.findings.query().submissions(stopped)).hasSize(1);
        assertThat(h.eventTypes(next)).contains("review-superseded");
    }

    @Test
    void aDismissedReviewKeepsTheDraftTheUserAccepted() throws Exception {
        // Wave M3 review, F16-1: dismiss runs abandoned, which discards the job's drafts
        JobId job = h.job();
        draft(job);
        PendingEdits edits = accepted();

        h.handler().abandoned(job);

        assertThat(hasDraft()).isTrue();
        assertThat(edits.pending(PR))
                .singleElement()
                .satisfies(e -> assertThat(e.finding()).isEqualTo(draftKey()));
    }

    @Test
    void aNewReviewStartedInPlaceOfAResumeKeepsTheDraftTheUserAccepted() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId stopped = h.job();
        started(repository, stopped);
        draft(stopped);
        repository.finish(
                stopped,
                ReviewOutcome.of(dev.joao.skeptic.core.job.JobStatus.BUDGET_EXCEEDED, "BUDGET", "cap"),
                h.clock.instant());
        PendingEdits edits = accepted();

        JobId next = h.job();
        h.handler().review(next, new ReviewContext());

        assertThat(h.eventTypes(next)).contains("review-superseded");
        assertThat(edits.pending(PR))
                .singleElement()
                .satisfies(e -> assertThat(h.findings.query().findings(PR))
                        .anyMatch(f -> f.key().equals(e.finding())));
    }

    private FindingKey draftKey() {
        return h.findings.query().findings(PR).stream()
                .filter(f -> f.fileId().equals(Optional.of(W9)))
                .findFirst()
                .orElseThrow()
                .key();
    }

    private PendingEdits accepted() {
        PendingEdits edits = FindingsModule.pendingEdits(h.db.dataSource(), h.git, h.ids, h.clock);
        FindingText text = new FindingText(
                "A draft the user accepted",
                "`scripts/build.sh:3`",
                "It builds.",
                Optional.of("It builds twice."),
                "rule");
        assertThat(edits.accept(draftKey(), text, "joao")).isInstanceOf(EditOutcome.Recorded.class);
        return edits;
    }

    @Test
    void aNewReviewThatEndsBeforeItRunsKeepsTheStoppedRunsDrafts() throws Exception {
        ReviewRunRepository repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
        JobId stopped = h.job();
        started(repository, stopped);
        draft(stopped);
        repository.finish(
                stopped,
                ReviewOutcome.of(dev.joao.skeptic.core.job.JobStatus.INTERRUPTED, "INTERRUPTED", "stop"),
                h.clock.instant());

        // No snapshot at that head: the new review ends before it records a run, so the stopped one stays resumable
        JobId next = h.job(Optional.of(ReviewHarness.MERGE_BASE));
        assertThat(h.handler().review(next, new ReviewContext()).reasonCode()).contains("NO_SNAPSHOT");

        assertThat(hasDraft()).isTrue();
    }
}
