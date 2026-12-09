package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.REVIEW_NAME;
import static dev.joao.skeptic.workflows.review.ReviewHarness.flag;
import static dev.joao.skeptic.workflows.review.ReviewHarness.scenarioReview;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * W8: every reason code of the review handler that no other test reaches, including the security-relevant ones (a
 * symbolic link or a second file in {@code work/review}, a file named for another PR), the size caps of W6, the
 * once-per-job repair of W7 and the cancel before promotion of W2. {@code PARSE_FAILED} is not here: the review
 * file parser never fails on bytes (see the FIX-6 report).
 */
class ReviewReasonCodesTest {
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

    @Test
    void aRunThatWritesNoReviewFileNeedsAttention() throws Exception {
        h.scenario("no-file");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertNoReviewFile(job, outcome);
    }

    /**
     * W8: a review file that isn't a review file. The parser reads any bytes (it only fails on a path it can't
     * read), so the handler's {@code PARSE_FAILED} can't happen from a run: such a file has no metadata table and
     * ends at the head check, never promoted.
     */
    @Test
    void aReviewFileWithNoStructureEndsAtTheHeadCheckAndIsNeverPromoted() throws Exception {
        Path scenario = temp.resolve("garbage");
        Files.createDirectories(scenario);
        Path source = ReviewHarness.scenarioPath("success");
        Files.copy(source.resolve("scenario.json"), scenario.resolve("scenario.json"));
        Files.copy(source.resolve("trace.jsonl"), scenario.resolve("trace.jsonl"));
        Files.write(scenario.resolve("review.md"), new byte[] {(byte) 0xff, 0, '|', '\n', '#', '\r'});
        h.env.put("FAKE_CLAUDE_SCENARIO", scenario.toString());
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("HEAD_MISMATCH");
        assertThat(outcome.reason()).hasValueSatisfying(r -> assertThat(r).contains("no metadata table"));
        assertThat(h.target()).doesNotExist();
    }

    @Test
    void aReviewFileForAnotherPrIsNeverPromoted() throws Exception {
        h.scenario("other-pr");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertNoReviewFile(job, outcome);
        assertThat(outcome.reason()).hasValueSatisfying(r -> assertThat(r).contains("NO-ISSUE_pr_102_review.md"));
    }

    @Test
    void twoReviewFilesForThePrNeedAttention() throws Exception {
        h.env.put(
                "FAKE_CLAUDE_AFTER",
                "cp \"$REVIEWS_DIR/" + REVIEW_NAME + "\" \"$REVIEWS_DIR/OTHER-1_pr_101_review.md\"");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertNoReviewFile(job, outcome);
    }

    @Test
    void aReviewFileTooLargeToCopyNeedsAttentionAndSaysSo() throws Exception {
        // Over the runner's 4 MB snapshot limit: the runner skips it and reports why
        h.env.put(
                "FAKE_CLAUDE_AFTER", "head -c 5000000 /dev/zero | tr '\\0' x >> \"$REVIEWS_DIR/" + REVIEW_NAME + "\"");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertSkipped(job, outcome);
    }

    @Test
    void aRunWithoutSystemInitAborts() throws Exception {
        h.scenario("no-init");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("NO_SYSTEM_INIT");
        assertThat(h.target()).doesNotExist();
        assertThat(h.findingRows()).isEmpty();
        assertThat(h.runs.find(job).orElseThrow().lintOutput()).isEmpty();
    }

    @Test
    void aServerToolSetOtherThanTheExpectedOneAborts() throws Exception {
        // The fake's system/init lists plan, source and submit_finding: a server that should list only two of them
        // has an extra tool
        h.expectedMcpTools = List.of("mcp__skeptic__plan", "mcp__skeptic__submit_finding");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("UNEXPECTED_MCP_TOOL");
        assertThat(h.target()).doesNotExist();
    }

    private void assertSkipped(JobId job, ReviewOutcome outcome) throws Exception {
        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("REVIEW_FILE_SKIPPED");
        assertThat(outcome.reason()).hasValueSatisfying(r -> assertThat(r).contains(REVIEW_NAME));
        assertThat(h.runs.find(job).orElseThrow().lintOutput())
                .as("lint never ran")
                .isEmpty();
        try (Stream<Path> files = Files.list(h.reviewsDir)) {
            assertThat(files).as("nothing promoted").isEmpty();
        }
        assertThat(h.findingRows()).isEmpty();
    }

    @Test
    void aSymbolicLinkInWorkReviewIsNeitherFollowedNorPromoted() throws Exception {
        Path outside = Files.writeString(temp.resolve("outside.md"), "a file outside the run\n");
        h.env.put(
                "FAKE_CLAUDE_AFTER",
                "rm \"$REVIEWS_DIR/" + REVIEW_NAME + "\" && ln -s '" + outside + "' \"$REVIEWS_DIR/" + REVIEW_NAME
                        + "\"");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertSkipped(job, outcome);
        assertThat(Files.isSymbolicLink(h.runDir(job).resolve("work/review").resolve(REVIEW_NAME)))
                .as("the agent's link is still there")
                .isTrue();
        assertThat(outside).hasContent("a file outside the run");
    }

    private void assertNoReviewFile(JobId job, ReviewOutcome outcome) throws Exception {
        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("NO_REVIEW_FILE");
        assertThat(h.runs.find(job).orElseThrow().lintOutput())
                .as("lint never ran")
                .isEmpty();
        try (Stream<Path> files = Files.list(h.reviewsDir)) {
            assertThat(files).as("nothing promoted").isEmpty();
        }
        assertThat(h.findingRows()).isEmpty();
    }

    @Test
    void aRenamedReviewFileNeedsAttentionBeforeLint() throws Exception {
        String existing = "OTHER-1_pr_101_review.md";
        byte[] before = scenarioReview("success");
        Files.write(h.reviewsDir.resolve(existing), before);
        // The agent drops the review file it was given and writes one under another name
        h.env.put("FAKE_CLAUDE_AFTER", "rm \"$REVIEWS_DIR/" + existing + "\"");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("REVIEW_FILE_RENAMED");
        assertThat(h.runs.find(job).orElseThrow().lintOutput())
                .as("lint never ran")
                .isEmpty();
        assertThat(h.reviewsDir.resolve(existing)).hasBinaryContent(before);
        assertThat(h.target()).doesNotExist();
        assertThat(h.findingRows()).isEmpty();
    }

    @Test
    void severalReviewFilesForThePrInTheReviewsDirectoryNeedAttentionBeforeAnythingStarts() throws Exception {
        Files.writeString(h.reviewsDir.resolve("A-1_pr_101_review.md"), "one\n");
        Files.writeString(h.reviewsDir.resolve("B-2_pr_101_review.md"), "two\n");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertAmbiguous(job, outcome);
    }

    @Test
    void aReviewFileThatIsASymbolicLinkNeedsAttentionBeforeAnythingStarts() throws Exception {
        Path outside = Files.writeString(temp.resolve("outside.md"), "elsewhere\n");
        Files.createSymbolicLink(h.target(), outside);
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertAmbiguous(job, outcome);
        assertThat(outside).hasContent("elsewhere");
    }

    private void assertAmbiguous(JobId job, ReviewOutcome outcome) throws Exception {
        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("AMBIGUOUS_REVIEW_FILE");
        assertThat(h.calls()).isEmpty();
        assertThat(h.tokens.issued).isEmpty();
        assertThat(h.runDir(job)).doesNotExist();
    }

    @Test
    void aLinterThatCannotRunNeedsAttentionWithoutARepair() throws Exception {
        h.scenario("lint-crash");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("LINT_ERROR");
        assertThat(outcome.reason()).hasValueSatisfying(r -> assertThat(r).contains("Traceback"));
        assertThat(h.calls()).hasSize(1);
        assertThat(h.target()).doesNotExist();
    }

    @Test
    void hugeLintOutputIsCutInTheRepairPromptAndInTheReason() throws Exception {
        h.scenario("lint-huge");
        h.resumeScenario("lint-huge");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("LINT_FAILED");
        String lint = h.runs.find(job).orElseThrow().lintOutput().orElseThrow();
        assertThat(lint.length()).as("the stub's output").isGreaterThan(200_000);
        assertThat(outcome.reason().orElseThrow())
                .hasSizeLessThanOrEqualTo(ReviewOutcome.REASON_LIMIT + 40)
                .contains("more characters cut");
        List<List<String>> calls = h.calls();
        assertThat(calls).as("the repair launched").hasSize(2);
        String prompt = flag(calls.get(1), "-p").orElseThrow();
        assertThat(prompt)
                .hasSizeLessThanOrEqualTo(ReviewHandler.REPAIR_LINT_LIMIT + 500)
                .contains("R005")
                .contains("more characters cut");
    }

    @Test
    void aChangedCopyOfThePreviousFileStopsTheResume() throws Exception {
        Files.write(h.target(), scenarioReview("success"));
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        Files.writeString(h.runDir(job).resolve("control/previous.md"), "changed\n");

        ReviewOutcome outcome = handler.review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("PREVIOUS_CHANGED");
        assertThat(h.calls()).hasSize(1);
        assertThat(h.target()).hasBinaryContent(scenarioReview("success"));
    }

    @Test
    void aResumeOverAReviewFileThatChangedOnDiskEndsFailedBeforeClaudeStarts() throws Exception {
        // Wave M2c review, F13-5: a later review's export wrote the user's edits into the file meanwhile
        Files.write(h.target(), scenarioReview("success"));
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        Files.writeString(h.target(), "exported by another review\n");

        ReviewOutcome outcome = handler.review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("REVIEW_FILE_CHANGED");
        assertThat(outcome.reason())
                .hasValueSatisfying(r -> assertThat(r).contains(h.target().toString()));
        assertThat(h.calls()).as("claude was not started again").hasSize(1);
        assertThat(h.target()).hasContent("exported by another review\n");
        // The run ended for good, so nothing offers it for a resume again
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
    }

    @Test
    void aResumeOfARunThatHadNoReviewFileEndsFailedWhenOneAppeared() throws Exception {
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        Files.createDirectories(h.target().getParent());
        Files.write(h.target(), scenarioReview("success"));

        ReviewOutcome outcome = handler.review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("REVIEW_FILE_CHANGED");
        assertThat(h.calls()).hasSize(1);
    }

    @Test
    void aResumeOverTheFileItReadGoesOn() throws Exception {
        Files.write(h.target(), scenarioReview("success"));
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);

        ReviewOutcome outcome = handler.review(job, new ReviewContext());

        assertThat(outcome.reasonCode()).isNotEqualTo(Optional.of("REVIEW_FILE_CHANGED"));
        assertThat(h.calls()).hasSize(2);
    }

    @Test
    void anExistingRunDirectoryIsNeverReused() throws Exception {
        JobId job = h.job();
        Path marker = Files.createDirectories(h.runDir(job)).resolve("someone-elses");
        Files.writeString(marker, "keep");

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("RUN_DIRECTORY_EXISTS");
        assertThat(marker).hasContent("keep");
        assertThat(h.calls()).isEmpty();
        assertThat(h.tokens.issued).isEmpty();
    }

    @Test
    void theOneRepairIsCountedAcrossAResume() throws Exception {
        h.scenario("lint-bad");
        h.resumeScenario("budget-exceeded");
        JobId job = h.job();
        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(h.runs.calls(job)).extracting(ReviewRuns.Call::kind).containsExactly("review", "repair");

        h.resumeScenario("lint-bad");
        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("LINT_FAILED");
        assertThat(h.runs.calls(job))
                .as("no second repair after the resume")
                .extracting(ReviewRuns.Call::kind)
                .containsExactly("review", "repair", "resume");
        assertThat(h.calls()).hasSize(3);
    }

    @Test
    void aCancelAfterParsingPromotesAndMergesNothing() throws Exception {
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        context.after("parse", context::cancel);

        ReviewOutcome outcome = h.handler().review(job, context);

        assertThat(outcome.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(h.target()).doesNotExist();
        assertThat(h.findingRows()).isEmpty();
        assertThat(h.runs.find(job).orElseThrow().promotedPath()).isEmpty();
    }

    @Test
    void longReasonsAreCut() {
        String reason = "x".repeat(10_000);
        ReviewOutcome outcome = ReviewOutcome.of(JobStatus.FAILED, "CODE", reason);
        assertThat(outcome.reason().orElseThrow())
                .startsWith("x".repeat(ReviewOutcome.REASON_LIMIT))
                .endsWith(" [" + (10_000 - ReviewOutcome.REASON_LIMIT) + " more characters cut]");
        String exact = "y".repeat(ReviewOutcome.REASON_LIMIT);
        assertThat(ReviewOutcome.of(JobStatus.FAILED, "CODE", exact).reason()).contains(exact);
    }
}
