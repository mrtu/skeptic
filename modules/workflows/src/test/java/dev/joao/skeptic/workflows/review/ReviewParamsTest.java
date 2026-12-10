package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MODEL;
import static dev.joao.skeptic.workflows.review.ReviewHarness.OTHER_MODEL;
import static dev.joao.skeptic.workflows.review.ReviewHarness.flag;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * W1: a review job's {@code params} choose the model and effort of its {@code claude} calls (contract
 * {@code NewJob.params}: {@code REVIEW: {effort, model}}), are validated, fall back to the settings, and what ran is
 * recorded. Expected values come from the params, never from the handler.
 */
class ReviewParamsTest {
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
    void theJobsParamsChooseTheEffortAndModelOfTheCall() throws Exception {
        JobId job = h.job(Optional.of(HEAD), "{\"effort\":\"low\",\"model\":\"" + OTHER_MODEL + "\"}");
        ReviewContext context = new ReviewContext();

        assertThat(h.handler().review(job, context).status()).isEqualTo(JobStatus.SUCCEEDED);

        List<String> argv = h.calls().getFirst();
        assertThat(flag(argv, "--effort")).contains("low");
        assertThat(flag(argv, "--model")).contains(OTHER_MODEL);
        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.effort()).contains("low");
        assertThat(run.model()).contains(OTHER_MODEL);
        assertThat(context.model()).contains(OTHER_MODEL + "/low");
    }

    @Test
    void handleRunsWithTheParamsTheQueuePasses() throws Exception {
        JobId job = h.job();

        h.handler().handle(job, "{\"effort\":\"medium\"}", new ReviewContext());

        assertThat(flag(h.calls().getFirst(), "--effort")).contains("medium");
        assertThat(h.runs.find(job).orElseThrow().effort()).contains("medium");
    }

    @Test
    void whatTheParamsLeaveOutComesFromTheSettings() throws Exception {
        JobId job = h.job(Optional.of(HEAD), "{\"effort\":\"xhigh\"}");

        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        List<String> argv = h.calls().getFirst();
        assertThat(flag(argv, "--effort")).contains("xhigh");
        assertThat(flag(argv, "--model")).contains(MODEL);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "{\"effort\":\"ultra\"}",
                "{\"effort\":\"HIGH\"}",
                "{\"model\":\"gpt-5\"}",
                "{\"effort\":3}",
                "{\"model\":null}",
                "{\"efort\":\"low\"}",
                "{\"context\":42}",
                "{\"context\":[\"a\"]}",
                "{\"context\":null}",
                "{\"effort\":\"low\",\"unrelated\":1}",
                "[]",
                "\"high\"",
                "not json"
            })
    void badParamsFailBeforeAnythingStarts(String params) throws Exception {
        JobId job = h.job(Optional.of(HEAD), params);

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("INVALID_PARAMS");
        assertThat(h.calls()).isEmpty();
        assertThat(h.tokens.issued).isEmpty();
        assertThat(h.runs.find(job)).isEmpty();
        assertThat(h.runDir(job)).doesNotExist();
    }

    @Test
    void anUnknownKeyIsRefusedAndNamed() {
        assertThat(ReviewParams.parse("{\"efort\":\"low\",\"model\":\"" + MODEL + "\"}", h.settings()))
                .isEqualTo(new ReviewParams.Parsed.Invalid(
                        "unknown review params [efort], expected [context, effort, model]"));
    }

    @Test
    void theContextIsReadTrimmedAndABlankOneIsNone() {
        ReviewSettings settings = h.settings();
        assertThat(ReviewParams.parse("{\"context\":\"  Look at the retry loop.\\n\"}", settings))
                .isEqualTo(new ReviewParams.Parsed.Valid(
                        new ReviewParams(MODEL, "high", Optional.of("Look at the retry loop."))));
        assertThat(ReviewParams.parse("{\"context\":\" \\n\\t \",\"effort\":\"low\"}", settings))
                .isEqualTo(new ReviewParams.Parsed.Valid(new ReviewParams(MODEL, "low", Optional.empty())));
        assertThat(ReviewParams.parse("{\"effort\":\"low\"}", settings))
                .isEqualTo(new ReviewParams.Parsed.Valid(new ReviewParams(MODEL, "low", Optional.empty())));
    }

    @Test
    void theContextIsAtMost2000CharactersAfterTrimmingAsTheApiChecks() {
        ReviewSettings settings = h.settings();
        String limit = "😀".repeat(2_000);
        assertThat(ReviewParams.parse("{\"context\":\" " + limit + " \"}", settings))
                .isEqualTo(new ReviewParams.Parsed.Valid(new ReviewParams(MODEL, "high", Optional.of(limit))));
        assertThat(ReviewParams.parse("{\"context\":\"" + "x".repeat(2_001) + "\"}", settings))
                .isEqualTo(new ReviewParams.Parsed.Invalid(
                        "params.context must be at most 2,000 characters after trimming, it has 2001"));
        assertThat(ReviewParams.parse("{\"context\":7}", settings))
                .isEqualTo(new ReviewParams.Parsed.Invalid("params.context must be a string"));
    }

    @Test
    void theModelMustBeAllowedByTheSettings() {
        ReviewSettings settings = h.settings();
        assertThat(settings.allowedModels()).containsExactlyInAnyOrder(MODEL, OTHER_MODEL);
        assertThat(ReviewParams.parse("{\"model\":\"" + OTHER_MODEL + "\"}", settings))
                .isEqualTo(new ReviewParams.Parsed.Valid(new ReviewParams(OTHER_MODEL, "high")));
        assertThat(ReviewParams.parse("{\"model\":\"claude-haiku-5-5\"}", settings))
                .isInstanceOfSatisfying(
                        ReviewParams.Parsed.Invalid.class,
                        i -> assertThat(i.reason()).contains(MODEL, OTHER_MODEL));
        assertThat(ReviewParams.parse("", settings))
                .isEqualTo(new ReviewParams.Parsed.Valid(new ReviewParams(MODEL, "high")));
    }

    @Test
    void aResumeRunsWithTheModelAndEffortTheJobStartedWith() throws Exception {
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job(Optional.of(HEAD), "{\"effort\":\"low\",\"model\":\"" + OTHER_MODEL + "\"}");
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);

        ReviewContext resumed = new ReviewContext(new BigDecimal("29.5"));
        assertThat(handler.review(job, "{}", resumed).status()).isEqualTo(JobStatus.SUCCEEDED);

        List<String> second = h.calls().get(1);
        assertThat(second).contains("--resume");
        assertThat(flag(second, "--effort")).contains("low");
        assertThat(flag(second, "--model")).contains(OTHER_MODEL);
        assertThat(resumed.model()).contains(OTHER_MODEL + "/low");
    }
}
