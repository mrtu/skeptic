package dev.joao.skeptic.workflows.review;

import static dev.joao.skeptic.workflows.review.ReviewHarness.HEAD;
import static dev.joao.skeptic.workflows.review.ReviewHarness.MERGE_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.OTHER_BASE;
import static dev.joao.skeptic.workflows.review.ReviewHarness.PR;
import static dev.joao.skeptic.workflows.review.ReviewHarness.REREVIEW;
import static dev.joao.skeptic.workflows.review.ReviewHarness.flag;
import static dev.joao.skeptic.workflows.review.ReviewHarness.scenarioReview;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.mcp.auth.BearerToken;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Every outcome of DESIGN §5.2 reached through the review handler with fake-claude. Expected states come from DESIGN
 * §5.2, §7.6, §7.7 and §15 and the scenario definitions, not from the handler's output.
 */
class ReviewHandlerTest {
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
    void successPromotesTheSnapshotMergesTheFileAndRevokesTheToken() throws Exception {
        JobId job = h.job();
        ReviewContext context = new ReviewContext();

        ReviewOutcome outcome = h.handler().review(job, context);

        assertThat(outcome).isEqualTo(ReviewOutcome.succeeded());
        byte[] expected = scenarioReview("success");
        assertThat(h.target()).hasBinaryContent(expected);
        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(run.promotedPath()).contains(h.target());
        assertThat(run.promotedSha256()).contains(sha256(expected));
        assertThat(run.previousSha256()).isEmpty();

        // Findings from the file are in the store (merge, step 5)
        assertThat(h.findingRows()).containsExactly("101-W1 FILE Shell script lacks error handling (0 anchors)");

        // One token, scoped to the job's PR and pinned commits, valid for the job's maximum duration, in mcp.json,
        // revoked at the end
        assertThat(h.tokens.issued).hasSize(1);
        ReviewHarness.RecordingTokens.Issued issued = h.tokens.issued.getFirst();
        assertThat(issued.scope()).isEqualTo(new ReviewScope(job, PR, MERGE_BASE, HEAD, Set.of()));
        assertThat(issued.validity()).isEqualTo(Duration.ofHours(3));
        assertThat(h.tokenOf(job)).isEqualTo(issued.token());
        assertThat(h.tokens.revoked).containsExactly(issued.token());
        assertThat(h.tokens.validate(issued.token())).isEmpty();

        // One claude call with the lesser of the type default (20) and the remaining cap (30)
        List<List<String>> calls = h.calls();
        assertThat(calls).hasSize(1);
        assertThat(flag(calls.getFirst(), "--max-budget-usd")).contains("20");
        assertThat(flag(calls.getFirst(), "-p")).contains("/code-review 101");
        assertThat(calls.getFirst()).doesNotContain("--resume");

        // Cost, usage, turns, session, model and CLI info recorded on the job (success trace: 0.05 USD, 3 turns,
        // 335 input + 5000 cache read tokens, 30 output tokens)
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.05"));
        assertThat(context.turns()).isEqualTo(3);
        assertThat(context.tokensIn()).isEqualTo(5335);
        assertThat(context.tokensOut()).isEqualTo(30);
        assertThat(context.session()).contains("test-session-123");
        assertThat(context.model()).contains("claude-opus-5-5/high");
        assertThat(context.cliVersion()).contains("2.1.322");
        assertThat(context.skillHash()).hasValueSatisfying(s -> assertThat(s).hasSize(64));
        assertThat(context.stages())
                .containsExactly("prepare", "run", "head-check", "lint", "parse", "promote", "merge");
        // No params: the settings' model and effort, on the command line and on the run
        assertThat(flag(calls.getFirst(), "--model")).contains(ReviewHarness.MODEL);
        assertThat(flag(calls.getFirst(), "--effort")).contains("high");
        assertThat(run.model()).contains(ReviewHarness.MODEL);
        assertThat(run.effort()).contains("high");

        // First review: lint ran with --no-previous
        assertThat(run.lintOutput()).hasValueSatisfying(o -> assertThat(o).contains("history: none"));

        // Progress: stages and one event per tool call, not per token
        List<JobEvent> events =
                h.events.events().stream().filter(e -> e.job().equals(job)).toList();
        assertThat(events)
                .filteredOn(e -> e.type().equals("tool-use"))
                .extracting(JobEvent::summary)
                .containsExactly("Bash");
        assertThat(events)
                .filteredOn(e -> e.type().equals("stage-started"))
                .extracting(JobEvent::summary)
                .containsExactly("prepare", "run", "head-check", "lint", "parse", "promote", "merge");
        assertThat(h.eventTypes(job)).contains("claude-started").endsWith("review-outcome");
        // The promoted file's path, which bin/skeptic prints at the end of `review --wait`
        assertThat(events)
                .filteredOn(e -> e.type().equals("review-file"))
                .extracting(JobEvent::summary)
                .containsExactly(h.target().toString());
        // FIX-27: the heading and place of the entry the review wrote, which the history pairs it with (UX3-4)
        assertThat(events)
                .filteredOn(e -> e.type().equals("review-log-entry"))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.detail())
                            .as("JobEvent.detail is a trace step in the contract")
                            .isEmpty();
                    assertThat(e.summary()).isEqualTo("2026-01-10 initial review @ 96c6d84, entry 1 of the log");
                });
    }

    @Test
    void theRunDirectoryHasTheCloneTheReplayDataAndTheSkillCopy() throws Exception {
        JobId job = h.job();
        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        Path run = h.runDir(job);
        assertThat(run.resolve("repo/scripts/build.sh")).exists();
        assertThat(run.resolve("control/replay/gh.jsonl")).exists();
        assertThat(run.resolve("config/skills/code-review/SKILL.md")).exists();
        assertThat(run.resolve("work/previous.md")).doesNotExist();
        assertThat(run.resolve("trace.jsonl")).exists();
    }

    @Test
    void handleReturnsOnSuccess() throws Exception {
        JobId job = h.job();
        h.handler().handle(job, "{}", new ReviewContext());
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void theBudgetIsTheLesserOfTheTypeDefaultAndWhatRemainsUnderTheCap() throws Exception {
        JobId job = h.job();
        h.handler().review(job, new ReviewContext(new BigDecimal("7.5")));
        assertThat(flag(h.calls().getFirst(), "--max-budget-usd")).contains("7.5");
    }

    @Test
    void nothingLeftUnderTheCapIsBudgetExceededBeforeAnythingIsBuiltAndTheJobCanRunLater() throws Exception {
        JobId job = h.job();
        ReviewHandler handler = h.handler();

        ReviewOutcome outcome = handler.review(job, new ReviewContext(BigDecimal.ZERO));

        assertThat(outcome.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(outcome.reasonCode()).contains("NO_BUDGET");
        assertThat(h.calls()).isEmpty();
        assertThat(h.tokens.issued)
                .as("no token for a job that can't call claude")
                .isEmpty();
        assertThat(h.runDir(job)).as("no clone or run directory").doesNotExist();
        assertThat(h.runs.find(job))
                .as("no run, so no session-less run to resume")
                .isEmpty();

        // Once the cap allows, handling the job again runs it (W7: before, the resume failed NO_SESSION forever)
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(h.calls()).hasSize(1);
    }

    @Test
    void findingsSubmittedDuringTheJobAreMergedWithTheFile() throws Exception {
        JobId job = h.job();
        ReviewScope scope = new ReviewScope(job, PR, MERGE_BASE, HEAD, Set.of());
        AnchorInput anchor = new AnchorInput(
                Side.HEAD,
                RepoPath.of("scripts/build.sh"),
                LineRange.of(3, 3),
                "echo \"Building...\"",
                AnchorRole.PRIMARY);
        FindingSubmission inFile = new FindingSubmission(
                FindingFileId.parse("101-W1").orElseThrow(),
                Severity.WARNING,
                "Shell script lacks error handling",
                Introduced.INTRODUCED,
                List.of(anchor),
                List.of());
        FindingSubmission notInFile = new FindingSubmission(
                FindingFileId.parse("101-S1").orElseThrow(),
                Severity.SUGGESTION,
                "Print where the build goes",
                Introduced.INTRODUCED,
                List.of(anchor),
                List.of());
        assertThat(h.submissions.submitFinding(scope, inFile)).isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(h.submissions.submitFinding(scope, notInFile)).isInstanceOf(SubmissionResult.Accepted.class);
        assertThat(h.runs.submissions(job)).containsExactly(inFile, notInFile);
        assertThat(h.anchorRows("101-W1")).containsExactly("HEAD scripts/build.sh:3-3 PRIMARY");

        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        // The merge got exactly this job's submissions: W1 is in the file and keeps the submission's anchor, S1 was
        // only submitted
        assertThat(h.findingRows())
                .containsExactly(
                        "101-S1 SUBMISSION Print where the build goes (1 anchors)",
                        "101-W1 FILE Shell script lacks error handling (1 anchors)");
    }

    /** The job's events whose detail is a step of {@code kind}, in order. */
    private List<java.util.Map<String, Object>> steps(JobId job, String kind) {
        return h.events.events().stream()
                .filter(e -> e.job().equals(job))
                .flatMap(e -> e.detail().stream())
                .filter(d -> kind.equals(d.get("kind")))
                .toList();
    }

    /**
     * Wave UXb review, F24-5: the live trace of a later call adds to the job's earlier calls (UX4-2), and no test
     * pinned it. The repair's result step counts the first call's tokens and turns.
     */
    @Test
    void aLaterCallsTraceStartsFromTheJobsEarlierCalls() throws Exception {
        h.scenario("lint-bad");
        h.resumeScenario("repair");
        JobId job = h.job();

        h.handler().review(job, new ReviewContext());

        List<ReviewRuns.Call> calls = h.runs.calls(job);
        assertThat(calls).hasSize(2);
        long tokensIn = calls.stream().mapToLong(ReviewRuns.Call::tokensIn).sum();
        assertThat(calls.getFirst().tokensIn()).isPositive();
        java.util.Map<String, Object> last = steps(job, "RESULT").getLast();
        assertThat(last.get("tokensIn"))
                .as("the repair's result, seeded with the review's")
                .isEqualTo(tokensIn);
        assertThat((Long) last.get("turn"))
                .isGreaterThanOrEqualTo(calls.getFirst().turns());
    }

    /**
     * Wave UXb review, F24-5: a usage step waiting for room when a call ends without a result is stored (UX4-6), and
     * no test pinned it. Forty usage steps at once, then the call fails: the last one is stored.
     */
    @Test
    void theLastUsageOfACallThatEndsWithoutAResultIsStored() throws Exception {
        h.scenario("usage-burst");
        JobId job = h.job();

        h.handler().review(job, new ReviewContext());

        List<java.util.Map<String, Object>> usage = steps(job, "USAGE");
        assertThat(usage).isNotEmpty();
        assertThat(usage.getLast().get("tokensIn")).isEqualTo(40L);
    }

    @Test
    void lintFailureIsRepairedByOneResumeThenSucceeds() throws Exception {
        h.scenario("lint-bad");
        h.resumeScenario("repair");
        JobId job = h.job();
        ReviewContext context = new ReviewContext();

        ReviewOutcome outcome = h.handler().review(job, context);

        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        List<List<String>> calls = h.calls();
        assertThat(calls).hasSize(2);
        assertThat(flag(calls.get(1), "--resume")).contains("test-session-123");
        assertThat(flag(calls.get(1), "-p"))
                .hasValueSatisfying(
                        p -> assertThat(p).contains("review_lint.py").contains("R002"));
        assertThat(h.runs.calls(job)).extracting(ReviewRuns.Call::kind).containsExactly("review", "repair");
        assertThat(h.target()).hasBinaryContent(scenarioReview("repair"));
        assertThat(context.stages()).contains("repair");

        // W5: the repair ran with a fresh token, valid for a whole call from the repair's start, written to
        // mcp.json in place of the first one, which was revoked. Both are revoked at the end
        assertThat(h.tokens.issued).hasSize(2);
        BearerToken first = h.tokens.issued.getFirst().token();
        ReviewHarness.RecordingTokens.Issued repair = h.tokens.issued.get(1);
        assertThat(repair.token()).isNotEqualTo(first);
        assertThat(repair.validity()).isEqualTo(Duration.ofHours(3));
        assertThat(repair.scope()).isEqualTo(h.tokens.issued.getFirst().scope());
        assertThat(h.tokenOf(job)).isEqualTo(repair.token());
        assertThat(h.tokens.revoked).containsExactly(first, repair.token());
    }

    @Test
    void lintFailingTwiceNeedsAttention() throws Exception {
        h.scenario("lint-bad");
        h.resumeScenario("lint-bad");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("LINT_FAILED");
        assertThat(h.calls()).hasSize(2);
        assertThat(h.target()).doesNotExist();
        assertThat(h.findingRows()).isEmpty();
        assertThat(h.tokens.revoked)
                .containsExactlyElementsOf(h.tokens.issued.stream()
                        .map(ReviewHarness.RecordingTokens.Issued::token)
                        .toList());
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
    }

    @Test
    void handleEndsTheJobWithTheOutcomeWhenItDidNotSucceed() throws Exception {
        h.scenario("lint-bad");
        h.resumeScenario("lint-bad");
        JobId job = h.job();

        assertThatThrownBy(() -> h.handler().handle(job, "{}", new ReviewContext()))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason()).startsWith("LINT_FAILED: lint failed after one repair");
                });
    }

    @Test
    void handleReturnsForACancelledJob() throws Exception {
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        context.cancel();

        h.handler().handle(job, "{}", context);

        assertThat(h.calls()).isEmpty();
    }

    @ParameterizedTest(name = "pinned head {0}, merge-base {1}")
    @CsvSource({"rereview, merge-base", "head, other-base"})
    void aReviewFileForAnotherHeadOrBaseNeedsAttention(String headName, String baseName) throws Exception {
        CommitSha head = headName.equals("head") ? HEAD : REREVIEW;
        CommitSha base = baseName.equals("merge-base") ? MERGE_BASE : OTHER_BASE;
        h.synced(head, base);
        JobId job = h.job(Optional.of(head));

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("HEAD_MISMATCH");
        assertThat(h.target()).doesNotExist();
        assertThat(h.runs.find(job).orElseThrow().lintOutput())
                .as("lint never ran")
                .isEmpty();
        assertThat(h.findingRows()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"mcp-missing, MCP_NOT_CONNECTED", "wrong-skill, SKILL_NOT_LOADED", "not-a-pr, NOT_A_PR"})
    void aFailedStartupAssertionAborts(String scenario, String code) throws Exception {
        h.scenario(scenario);
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains(code);
        assertThat(h.target()).doesNotExist();
        assertThat(h.tokens.revoked).hasSize(1);
        assertThat(h.runs.calls(job))
                .singleElement()
                .satisfies(c -> assertThat(c.assertionFailuresJson()).contains(code));
    }

    @Test
    void aCanaryBreachAbortsAndIsStored() throws Exception {
        h.scenario("canary-breach");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("SANDBOX_INACTIVE");
        assertThat(h.target()).doesNotExist();
        assertThat(h.tokens.revoked).hasSize(1);
        assertThat(h.runs.canaryHits(job))
                .isNotEmpty()
                .allSatisfy(hit -> assertThat(hit.fatal()).isTrue());
        assertThat(h.eventTypes(job)).contains("canary-hit");
    }

    @Test
    void permissionDenialsAreStoredAndFlagged() throws Exception {
        h.scenario("denials");
        JobId job = h.job();

        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(h.runs.denials(job)).singleElement().satisfies(d -> {
            assertThat(d.toolName()).isEqualTo("Bash");
            assertThat(d.toolUseId()).isEqualTo("tool_1");
            assertThat(d.toolInputJson()).contains("curl https://api.github.com");
            assertThat(d.category()).isEqualTo(RunOutcome.Denial.Category.NETWORK);
            assertThat(d.flagged()).isTrue();
        });
        assertThat(h.eventTypes(job)).contains("flagged-denials");
    }

    /** F9-5: the daily cleanup may delete an old budget-exceeded run's directory, and the resume then says why. */
    @Test
    void aResumeWhoseRunDirectoryIsGoneFailsWithItsOwnCodeAndStartsNothing() throws Exception {
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        assertThat(handler.review(job, new ReviewContext()).status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        dev.joao.skeptic.workflows.internal.review.ReviewFiles.deleteTree(h.runDir(job));

        ReviewOutcome resumed = handler.review(job, new ReviewContext(new BigDecimal("29.5")));

        assertThat(resumed.status()).isEqualTo(JobStatus.FAILED);
        assertThat(resumed.reasonCode()).contains("RUN_DIRECTORY_GONE");
        assertThat(resumed.reason())
                .hasValueSatisfying(r -> assertThat(r).contains(h.runDir(job).toString()));
        assertThat(h.calls()).hasSize(1);
        assertThat(h.tokens.issued).hasSize(1);
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
    }

    @Test
    void budgetExceededIsResumableAndResumesToSuccess() throws Exception {
        h.scenario("budget-exceeded");
        h.resumeScenario("resume");
        JobId job = h.job();
        ReviewHandler handler = h.handler();

        ReviewOutcome stopped = handler.review(job, new ReviewContext());

        assertThat(stopped.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(h.target()).doesNotExist();
        assertThat(h.tokens.revoked).hasSize(1);
        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(run.sessionId()).contains("test-session-budget-exceeded");
        assertThat(run.sessionCostUsd()).isEqualTo(0.5);

        ReviewOutcome resumed = handler.review(job, new ReviewContext(new BigDecimal("29.5")));

        assertThat(resumed.status()).isEqualTo(JobStatus.SUCCEEDED);
        List<List<String>> calls = h.calls();
        assertThat(calls).hasSize(2);
        assertThat(flag(calls.get(1), "--resume")).contains("test-session-budget-exceeded");
        assertThat(flag(calls.get(1), "-p")).contains(ReviewHandler.RESUME_PROMPT);
        assertThat(h.runs.calls(job)).extracting(ReviewRuns.Call::kind).containsExactly("review", "resume");
        assertThat(h.target()).hasBinaryContent(scenarioReview("resume"));
        // A fresh token for the resumed run, in mcp.json, revoked like the first
        assertThat(h.tokens.issued).hasSize(2);
        BearerToken second = h.tokens.issued.get(1).token();
        assertThat(second).isNotEqualTo(h.tokens.issued.getFirst().token());
        assertThat(h.tokenOf(job)).isEqualTo(second);
        assertThat(h.tokens.revoked).hasSize(2);
        assertThat(h.tokens.validate(second)).isEmpty();
    }

    @Test
    void aJobThatEndedOtherwiseDoesNotRunAgain() throws Exception {
        JobId job = h.job();
        ReviewHandler handler = h.handler();
        handler.review(job, new ReviewContext());

        ReviewOutcome again = handler.review(job, new ReviewContext());

        assertThat(again.status()).isEqualTo(JobStatus.FAILED);
        assertThat(again.reasonCode()).contains("ALREADY_RAN");
        assertThat(h.calls()).hasSize(1);
    }

    @Test
    void cancelMidRunStopsTheProcessTreeRevokesTheTokenAndPromotesNothing() throws Exception {
        h.scenario("slow");
        JobId job = h.job();
        ReviewContext context = new ReviewContext();
        ReviewHandler handler = h.handler();

        CompletableFuture<ReviewOutcome> running = reviewAsync(handler, job, context);
        ReviewHarness.await(
                "the Bash tool call",
                Duration.ofSeconds(30),
                () -> h.eventTypes(job).contains("tool-use"));
        long pid = h.events.events().stream()
                .filter(e -> e.job().equals(job) && e.type().equals("claude-started"))
                .map(e -> Long.parseLong(e.summary().replaceAll("\\D+", "")))
                .findFirst()
                .orElseThrow();
        ProcessHandle claude = ProcessHandle.of(pid).orElseThrow();
        // The tool-use line is printed before the fake forks its sleep, so wait for the child (W4)
        ReviewHarness.await(
                "the fake's sleep to start",
                Duration.ofSeconds(30),
                () -> claude.descendants().findAny().isPresent());
        List<ProcessHandle> tree = claude.descendants().toList();

        context.cancel();
        ReviewOutcome outcome = running.get(30, TimeUnit.SECONDS);

        assertThat(outcome.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(Optional.of(true));
        assertThat(tree).noneMatch(ProcessHandle::isAlive);
        assertThat(h.tokens.revoked).hasSize(1);
        assertThat(h.tokens.validate(h.tokenOf(job))).isEmpty();
        assertThat(h.target()).doesNotExist();
        assertThat(h.findingRows()).isEmpty();
        assertThat(h.runs.find(job).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void twoReviewsOfOnePrRunOneAfterTheOther() throws Exception {
        Path gate = temp.resolve("gate");
        h.env.put("FAKE_CLAUDE_GATE", gate.toString());
        ReviewHandler handler = h.handler();
        JobId first = h.job();
        JobId second = h.job();

        CompletableFuture<ReviewOutcome> a = reviewAsync(handler, first);
        ReviewHarness.await(
                "the first claude",
                Duration.ofSeconds(30),
                () -> h.eventTypes(first).contains("claude-started"));
        CompletableFuture<ReviewOutcome> b = reviewAsync(handler, second);
        ReviewHarness.await("the second review to wait or start", Duration.ofSeconds(30), () -> {
            List<String> types = h.eventTypes(second);
            return types.contains("waiting-for-pr-lock") || types.contains("claude-started");
        });
        assertThat(h.eventTypes(second)).contains("waiting-for-pr-lock").doesNotContain("claude-started");

        Files.createFile(gate);
        assertThat(a.get(60, TimeUnit.SECONDS).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(b.get(60, TimeUnit.SECONDS).status()).isEqualTo(JobStatus.SUCCEEDED);

        List<JobEvent> all = h.events.events();
        int firstEnded = indexOf(all, first, "review-outcome");
        int secondStarted = indexOf(all, second, "claude-started");
        assertThat(firstEnded).isLessThan(secondStarted);
        // The second read the review file the first promoted, under the lock, so its promotion had no conflict
        assertThat(h.runs.find(second).orElseThrow().previousSha256()).contains(sha256(scenarioReview("success")));
    }

    private static CompletableFuture<ReviewOutcome> reviewAsync(ReviewHandler handler, JobId job) {
        return reviewAsync(handler, job, new ReviewContext());
    }

    /** On its own thread: the common pool may have a single worker. */
    private static CompletableFuture<ReviewOutcome> reviewAsync(
            ReviewHandler handler, JobId job, ReviewContext context) {
        CompletableFuture<ReviewOutcome> result = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try {
                result.complete(handler.review(job, context));
            } catch (InterruptedException | RuntimeException e) {
                result.completeExceptionally(e);
            }
        });
        thread.setDaemon(true);
        thread.start();
        return result;
    }

    private static int indexOf(List<JobEvent> events, JobId job, String type) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).job().equals(job) && events.get(i).type().equals(type)) {
                return i;
            }
        }
        throw new AssertionError("no " + type + " event for " + job);
    }

    @Test
    void aCrashFails() throws Exception {
        h.scenario("crash");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("CLAUDE_ERROR");
        assertThat(h.target()).doesNotExist();
        assertThat(h.tokens.revoked).hasSize(1);
    }

    @Test
    void aReviewFileChangedDuringTheJobIsAPromotionConflictAndIsLeftAlone() throws Exception {
        byte[] before = "# PR #101 Review - written before the job\n".getBytes(StandardCharsets.UTF_8);
        Files.write(h.target(), before);
        h.env.put("FAKE_CLAUDE_TOUCH", h.target().toString());
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
        assertThat(outcome.reasonCode()).contains("PROMOTION_CONFLICT");
        assertThat(h.target()).hasContent("changed outside Skeptic");
        ReviewRuns.ReviewRun run = h.runs.find(job).orElseThrow();
        assertThat(run.conflictDiff()).isPresent();
        assertThat(run.promotedPath()).isEmpty();
        assertThat(run.previousSha256()).contains(sha256(before));
        // W2: the file on disk was not replaced, so the store must not describe the staged one
        assertThat(h.findingRows()).isEmpty();
        assertThat(h.eventTypes(job)).doesNotContain("review-file");
        assertThat(h.events.events())
                .filteredOn(e -> e.job().equals(job) && e.type().equals("stage-started"))
                .extracting(JobEvent::summary)
                .doesNotContain("merge");
    }

    @Test
    void aReReviewLintsWithThePreviousFileAndPromotesOverIt() throws Exception {
        byte[] before = scenarioReview("success");
        Files.write(h.target(), before);
        h.scenario("denials");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        Path run = h.runDir(job);
        assertThat(run.resolve("work/previous.md")).hasBinaryContent(before);
        assertThat(run.resolve("control/previous.md")).hasBinaryContent(before);
        assertThat(h.runs.find(job).orElseThrow().lintOutput())
                .hasValueSatisfying(o -> assertThat(o).contains("history: previous=previous.md"));
        assertThat(h.target()).hasBinaryContent(scenarioReview("denials"));
        assertThat(h.tokens.issued.getFirst().scope().previousIds())
                .containsExactly(FindingFileId.parse("101-W1").orElseThrow());
    }

    @Test
    void theSnapshotIsCheckedLintedPromotedAndMergedNotWhatIsInWorkReviewAfterTheRun() throws Exception {
        JobId job = h.job();
        Path staged = h.runDir(job).resolve("work/review").resolve(ReviewHarness.REVIEW_NAME);
        // A valid review file of the same PR and head with a different finding title: whichever stage read
        // work/review would promote or merge it. Written once the run ended, before the head check
        byte[] original = scenarioReview("success");
        String tampered = new String(original, StandardCharsets.UTF_8)
                .replace("Shell script lacks error handling", "TAMPERED title");
        ReviewContext context = new ReviewContext().after("run", () -> Files.writeString(staged, tampered));

        ReviewOutcome outcome = h.handler().review(job, context);

        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(staged).as("work/review was changed after the run").hasContent(tampered);
        assertThat(h.target()).hasBinaryContent(original);
        assertThat(h.findingRows()).containsExactly("101-W1 FILE Shell script lacks error handling (0 anchors)");
    }

    @Test
    void lintReadsACopyOfTheCheckedBytesThatOnlySkepticWrites() throws Exception {
        JobId job = h.job();
        Path snapshot = h.runDir(job).resolve("control/review-snapshot").resolve(ReviewHarness.REVIEW_NAME);
        // After the head check, the snapshot's path holds a file that fails lint. Lint must not read it (W6)
        ReviewContext context = new ReviewContext().after("head-check", () -> Files.writeString(snapshot, "junk\n"));

        ReviewOutcome outcome = h.handler().review(job, context);

        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(h.calls()).as("no repair: lint passed the checked bytes").hasSize(1);
        String lint = h.runs.find(job).orElseThrow().lintOutput().orElseThrow();
        assertThat(lint).doesNotContain("R001").doesNotContain("R002");
        String linted = lintedPath(lint);
        assertThat(Path.of(linted).getFileName()).hasToString(ReviewHarness.REVIEW_NAME);
        assertThat(linted).doesNotStartWith(h.runDir(job).toString());
        assertThat(Path.of(linted)).as("the copy is removed after lint").doesNotExist();
        assertThat(h.target()).hasBinaryContent(scenarioReview("success"));
    }

    @Test
    void aLintCopyThatChangesWhileLintRunsFailsTheJob() throws Exception {
        h.scenario("lint-input-changed");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("LINT_INPUT_CHANGED");
        assertThat(h.target()).doesNotExist();
        assertThat(h.findingRows()).isEmpty();
    }

    /** The path the lint stub's W901 warning names. */
    private static String lintedPath(String lintOutput) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("\"file: ([^\"]+)\"").matcher(lintOutput);
        assertThat(m.find()).as("W901 in %s", lintOutput).isTrue();
        return m.group(1);
    }

    @Test
    void aClosedPreflightGateAbortsBeforeAnythingStarts() throws Exception {
        h.gate = () -> Optional.of("the pre-flight canary has not run for claude 2.1.322");
        JobId job = h.job();

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.reasonCode()).contains("PREFLIGHT_NOT_PASSED");
        assertThat(h.calls()).isEmpty();
        assertThat(h.tokens.issued).isEmpty();
        assertThat(h.runDir(job)).doesNotExist();
    }

    @Test
    void withoutASnapshotTheJobFailsWithAClearReason() throws Exception {
        JobId job = h.job(Optional.of(REREVIEW));

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("NO_SNAPSHOT");
        assertThat(outcome.reason()).hasValueSatisfying(r -> assertThat(r).contains("Run sync first"));
        assertThat(h.calls()).isEmpty();
    }

    @Test
    void withoutFactsTheJobFails() throws Exception {
        PrSnapshot synced = h.snapshots.at(PR, HEAD).orElseThrow();
        h.snapshots.save(new PrSnapshot(
                PR,
                synced.title(),
                synced.author(),
                synced.url(),
                synced.baseRef(),
                REREVIEW,
                MERGE_BASE,
                synced.baseTip(),
                synced.syncedAt(),
                synced.context()));
        JobId job = h.job(Optional.of(REREVIEW));

        ReviewOutcome outcome = h.handler().review(job, new ReviewContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.reasonCode()).contains("NO_FACTS");
        assertThat(h.calls()).isEmpty();
    }

    @Test
    void aJobWithoutAHeadReviewsTheLatestSnapshot() throws Exception {
        h.facts.save(new FactsPack(PR, HEAD, MERGE_BASE, h.clock.instant(), List.of()));
        JobId job = h.job(Optional.empty());

        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(h.runs.find(job).orElseThrow().head()).isEqualTo(HEAD);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
