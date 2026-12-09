package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MODEL;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.Promoter;
import dev.joao.skeptic.workflows.internal.review.ReviewFiles;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The loose ends of the re-merge at start-up (wave 4 review, F9-3). */
class ReviewRemergeTest {
    @TempDir
    Path temp;

    private ReviewHarness h;
    private ReviewRunRepository repository;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
        repository = new ReviewRunRepository(h.db.dataSource(), h.findings.query());
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private JobId mergeFailed() throws Exception {
        h.mergers = real -> (FindingMerger) (pr, file, job) -> {
            throw new IllegalStateException("SQLITE_BUSY");
        };
        JobId job = h.job();
        assertThat(h.handler().review(job, new ReviewContext()).reasonCode()).contains("MERGE_FAILED");
        h.mergers = real -> real;
        return job;
    }

    @Test
    void aPromotedFileChangedSinceIsMarkedSupersededAndNotLookedAtAgain() throws Exception {
        JobId job = mergeFailed();
        Files.writeString(h.target(), "edited by the user\n");

        assertThat(h.handler().remergePromoted()).isZero();

        assertThat(repository.promotedNotMerged()).isEmpty();
        assertThat(h.runs.find(job).orElseThrow().reasonCode()).contains("PROMOTED_FILE_CHANGED");
        assertThat(h.findingRows()).isEmpty();
    }

    @Test
    void aReMergeRecordsTheRunAsSucceededSoItIsNotResumed() throws Exception {
        JobId job = mergeFailed();

        assertThat(h.handler().remergePromoted()).isEqualTo(1);

        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(run.reasonCode()).contains("MERGED_AT_START");
        assertThat(h.eventTypes(job)).contains("review-merged");
    }

    @Test
    void thePromotionIsRecordedBeforeTheFileIsWritten() throws Exception {
        // A JVM death between the rename and the record left a promoted file the store never learnt of
        JobId job = h.job();
        AtomicInteger checked = new AtomicInteger();
        h.promoter = real -> (Promoter) (staged, target, previous) -> {
            assertThat(h.runs.find(job).orElseThrow().promotedPath()).contains(target);
            assertThat(h.runs.find(job).orElseThrow().promotedSha256()).contains(ReviewFiles.sha256(staged));
            checked.incrementAndGet();
            return real.promote(staged, target, previous);
        };

        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(checked.get()).isEqualTo(1);
    }

    @Test
    void aRefusedPromotionClearsTheRecord() throws Exception {
        JobId job = h.job();
        h.promoter = real -> (Promoter) (staged, target, previous) -> new Promoter.PromotionResult.Conflict("diff");

        assertThat(h.handler().review(job, new ReviewContext()).reasonCode()).contains("PROMOTION_CONFLICT");

        assertThat(h.runs.find(job).orElseThrow().promotedPath()).isEmpty();
    }

    @Test
    void aPromotionRecordedButNeverWrittenIsClearedAtTheNextStartSoTheRunCanResume() throws Exception {
        // The JVM died after the record and before the rename: the file still has the bytes the run started from
        Files.createDirectories(h.target().getParent());
        byte[] previous = ReviewHarness.scenarioReview("success");
        Files.write(h.target(), previous);
        JobId job = h.job();
        repository.start(
                job,
                PR,
                HEAD,
                MERGE_BASE,
                h.runDir(job),
                Optional.of(h.target().getFileName().toString()),
                Optional.of(ReviewFiles.sha256(previous)),
                MODEL,
                "high",
                h.clock.instant());
        repository.recordPromotion(job, h.target(), "0".repeat(64));

        h.handler().markInterruptedRuns();

        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.promotedPath()).isEmpty();
        assertThat(run.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(repository.promotedNotMerged()).isEmpty();
    }

    private final List<String> settled = new ArrayList<>();

    private boolean settle(JobId job, JobStatus to, String reason) {
        settled.add(job.value() + " " + to + " " + reason);
        return true;
    }

    @Test
    void aSupersededRunIsNoLongerResumableAndItsJobIsSettled() throws Exception {
        // The JVM died after the promotion was recorded, and the file changed before the next start
        Files.createDirectories(h.target().getParent());
        byte[] previous = ReviewHarness.scenarioReview("success");
        Files.write(h.target(), previous);
        JobId job = h.job();
        repository.start(
                job,
                PR,
                HEAD,
                MERGE_BASE,
                Files.createDirectories(h.runDir(job)),
                Optional.of(h.target().getFileName().toString()),
                Optional.of(ReviewFiles.sha256(previous)),
                MODEL,
                "high",
                h.clock.instant());
        repository.recordPromotion(job, h.target(), "0".repeat(64));
        Files.writeString(h.target(), "edited by the user\n");
        h.status(job, JobStatus.INTERRUPTED);

        h.handler().markInterruptedRuns(this::settle);

        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.reasonCode()).contains("PROMOTED_FILE_CHANGED");
        assertThat(run.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(ResumableReviews.of(h.runs, id -> Optional.ofNullable(h.jobs.get(id)))
                        .of(PR))
                .isEmpty();
        assertThat(settled)
                .singleElement()
                .asString()
                .startsWith(job.value() + " NEEDS_ATTENTION PROMOTED_FILE_CHANGED: ");
    }

    @Test
    void aReMergeAtStartSettlesTheJobAsSucceeded() throws Exception {
        JobId job = mergeFailed();

        h.handler().markInterruptedRuns(this::settle);

        assertThat(settled).singleElement().asString().startsWith(job.value() + " SUCCEEDED MERGED_AT_START: ");
    }

    @Test
    void aStartUpWithNothingToMergeSettlesNothing() throws Exception {
        assertThat(h.handler().markInterruptedRuns(this::settle)).isZero();

        assertThat(settled).isEmpty();
    }
}
