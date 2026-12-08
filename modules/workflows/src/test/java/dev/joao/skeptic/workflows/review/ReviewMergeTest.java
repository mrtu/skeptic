package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static dev.joao.skeptic.workflows.review.ReviewHarness.scenarioReview;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingMerger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The findings store changes only after a promotion (Fable review of wave 3): a re-review's live submission of an
 * already promoted finding changes nothing unless that review's own file is promoted and merged (F5-1), and a merge
 * that fails after the promotion is a {@code MERGE_FAILED} that names the file and is merged again at the next start
 * (F6-4).
 */
class ReviewMergeTest {
    private static final FindingFileId W1 = FindingFileId.parse("101-W1").orElseThrow();
    private static final RepoPath BUILD = RepoPath.of("scripts/build.sh");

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

    private static FindingSubmission w1(String title, Introduced introduced, String note) {
        return new FindingSubmission(
                W1,
                Severity.WARNING,
                title,
                introduced,
                List.of(new AnchorInput(
                        Side.HEAD, BUILD, LineRange.of(3, 3), "echo \"Building...\"", AnchorRole.PRIMARY)),
                List.of(new FlowStep(Optional.empty(), Optional.of(BUILD), OptionalInt.of(3), note, false)));
    }

    private void submit(JobId job, FindingSubmission s) {
        ReviewScope scope = new ReviewScope(job, PR, MERGE_BASE, HEAD, Set.of(W1));
        assertThat(h.submissions.submitFinding(scope, s)).isInstanceOf(SubmissionResult.Accepted.class);
    }

    /** The first review: its agent submits W1, the file has W1, and both are promoted and merged. */
    private FindingView firstReview() throws Exception {
        JobId job = h.job();
        submit(job, w1("Shell script lacks error handling", Introduced.INTRODUCED, "first"));
        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);
        FindingView promoted = w1();
        assertThat(promoted.status()).isEqualTo(FindingStatus.OPEN);
        assertThat(promoted.flow())
                .singleElement()
                .satisfies(f -> assertThat(f.note()).isEqualTo("first"));
        return promoted;
    }

    private FindingView w1() {
        return h.findings.query().findings(PR).stream()
                .filter(f -> f.fileId().equals(Optional.of(W1)))
                .findFirst()
                .orElseThrow();
    }

    enum Ending {
        CANCELLED,
        NEEDS_ATTENTION,
        PROMOTION_CONFLICT
    }

    @ParameterizedTest
    @EnumSource(Ending.class)
    void aReReviewThatSubmitsAChangedFindingAndDoesNotPromoteLeavesThePromotedFindingAlone(Ending ending)
            throws Exception {
        FindingView promoted = firstReview();
        JobId rereview = h.job();
        FindingSubmission changed = w1("A rewritten title", Introduced.PRE_EXISTING, "rewritten");
        // The agent submits through MCP while the job runs, before any lint, head or byte check
        ReviewContext context = new ReviewContext();
        context.after("prepare", () -> {
            submit(rereview, changed);
            if (ending == Ending.CANCELLED) {
                context.cancel();
            }
        });
        switch (ending) {
            case CANCELLED -> {}
            case NEEDS_ATTENTION -> {
                h.scenario("lint-bad");
                h.resumeScenario("lint-bad");
            }
            case PROMOTION_CONFLICT -> h.env.put("FAKE_CLAUDE_TOUCH", h.target().toString());
        }

        ReviewOutcome outcome = h.handler().review(rereview, context);

        assertThat(outcome.status())
                .isEqualTo(ending == Ending.CANCELLED ? JobStatus.CANCELLED : JobStatus.NEEDS_ATTENTION);
        if (ending == Ending.PROMOTION_CONFLICT) {
            assertThat(outcome.reasonCode()).contains("PROMOTION_CONFLICT");
        }
        assertThat(h.findings.query().submissions(rereview)).containsExactly(changed);
        assertThat(w1()).isEqualTo(promoted);
    }

    /**
     * F9-1: a first review submits W1 live and ends without promoting. Its draft is gone, and the next review, which
     * promotes W1 without submitting it, does not inherit its anchors, flow or introduced.
     */
    @ParameterizedTest
    @EnumSource(Ending.class)
    void theLiveDraftsOfAReviewThatPromotedNothingAreDiscardedAndNeverReachALaterFinding(Ending ending)
            throws Exception {
        JobId first = h.job();
        ReviewContext context = new ReviewContext();
        context.after("prepare", () -> {
            submit(first, w1("Shell script lacks error handling", Introduced.INTRODUCED, "first"));
            assertThat(h.findingRows())
                    .containsExactly("101-W1 SUBMISSION Shell script lacks error handling (1 anchors)");
            if (ending == Ending.CANCELLED) {
                context.cancel();
            }
        });
        switch (ending) {
            case CANCELLED -> {}
            case NEEDS_ATTENTION -> {
                h.scenario("lint-bad");
                h.resumeScenario("lint-bad");
            }
            case PROMOTION_CONFLICT -> h.env.put("FAKE_CLAUDE_TOUCH", h.target().toString());
        }

        ReviewOutcome outcome = h.handler().review(first, context);

        assertThat(outcome.status())
                .isEqualTo(ending == Ending.CANCELLED ? JobStatus.CANCELLED : JobStatus.NEEDS_ATTENTION);
        assertThat(h.findingRows())
                .as("no draft of a job that promoted nothing")
                .isEmpty();
        assertThat(h.findings.query().submissions(first)).hasSize(1);

        h.env.remove("FAKE_CLAUDE_TOUCH");
        Files.deleteIfExists(h.target());
        h.scenario("success");
        JobId second = h.job();
        assertThat(h.handler().review(second, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        FindingView promoted = w1();
        assertThat(promoted.anchors()).isEmpty();
        assertThat(promoted.flow()).isEmpty();
        assertThat(promoted.introduced()).isEmpty();
    }

    @Test
    void aReReviewThatPromotesAppliesItsSubmissionAfterThePromotion() throws Exception {
        FindingView promoted = firstReview();
        JobId rereview = h.job();
        FindingSubmission changed = w1("A rewritten title", Introduced.PRE_EXISTING, "rewritten");
        List<FindingView> atPromote = new java.util.ArrayList<>();
        ReviewContext context = new ReviewContext()
                .after("prepare", () -> submit(rereview, changed))
                .after("promote", () -> atPromote.add(w1()));

        assertThat(h.handler().review(rereview, context).status()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(atPromote)
                .as("still the first review's finding when the file is promoted")
                .containsExactly(promoted);
        FindingView merged = w1();
        assertThat(merged.key()).isEqualTo(promoted.key());
        assertThat(merged.title()).as("the file's text wins").isEqualTo(promoted.title());
        assertThat(merged.introduced()).contains(Introduced.PRE_EXISTING);
        assertThat(merged.flow())
                .singleElement()
                .satisfies(f -> assertThat(f.note()).isEqualTo("rewritten"));
    }

    @Test
    void aMergeThatFailsAfterThePromotionNeedsAttentionNamesTheFileAndIsMergedAtTheNextStart() throws Exception {
        AtomicInteger failures = new AtomicInteger();
        h.mergers = real -> (pr, file, job) -> {
            if (failures.getAndIncrement() == 0) {
                throw new IllegalStateException("SQLITE_BUSY");
            }
            return real.mergeAndPersist(pr, file, job);
        };
        JobId job = h.job();
        submit(job, w1("Shell script lacks error handling", Introduced.INTRODUCED, "first"));
        ReviewHandler handler = h.handler();

        ReviewOutcome outcome = handler.review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("MERGE_FAILED");
        assertThat(outcome.reason())
                .hasValueSatisfying(
                        r -> assertThat(r).contains(h.target().toString()).contains("SQLITE_BUSY"));
        assertThat(h.target()).hasBinaryContent(scenarioReview("success"));
        assertThat(h.findingRows()).containsExactly("101-W1 SUBMISSION Shell script lacks error handling (1 anchors)");
        assertThat(h.runs.find(job).orElseThrow().promotedPath()).contains(h.target());

        // The next start merges it, once
        assertThat(handler.markInterruptedRuns()).isZero();

        assertThat(h.findingRows()).containsExactly("101-W1 FILE Shell script lacks error handling (1 anchors)");
        assertThat(w1().status()).isEqualTo(FindingStatus.OPEN);
        assertThat(h.eventTypes(job)).contains("review-merged");
        assertThat(handler.remergePromoted()).isZero();
        assertThat(failures.get()).isEqualTo(2);
    }

    @Test
    void aPromotedFileChangedBeforeTheNextStartIsNotMergedThen() throws Exception {
        h.mergers = real -> (FindingMerger) (pr, file, job) -> {
            throw new IllegalStateException("SQLITE_BUSY");
        };
        JobId job = h.job();
        ReviewHandler failing = h.handler();
        assertThat(failing.review(job, new ReviewContext()).reasonCode()).contains("MERGE_FAILED");
        Files.writeString(h.target(), "edited by the user\n");
        h.mergers = real -> real;

        assertThat(h.handler().remergePromoted()).isZero();

        assertThat(h.findingRows()).isEmpty();
    }

    @Test
    void aSuccessfulReviewIsNotMergedAgainAtTheNextStart() throws Exception {
        AtomicInteger merges = new AtomicInteger();
        h.mergers = real -> (pr, file, job) -> {
            merges.incrementAndGet();
            return real.mergeAndPersist(pr, file, job);
        };
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(handler.remergePromoted()).isZero();

        assertThat(merges.get()).isEqualTo(1);
    }
}
