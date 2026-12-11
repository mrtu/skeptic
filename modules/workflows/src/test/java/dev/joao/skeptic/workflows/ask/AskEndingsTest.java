package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.ai.stream.ResultEvent;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.ClosedEdit;
import dev.joao.skeptic.findings.edits.EditState;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.PostOutcome;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.workflows.internal.ask.AskRunRepository;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

/**
 * The endings of the wave THR review (T4-1 to T4-6, T3-1), against fake-claude: what a stopped reply is charged, what
 * an aborted one leaves acceptable, what a note posted while the ask waits does to it, what a reply is granted while
 * other jobs run on the head, and what the start-up does with a run the last process left. Every cost is an amount.
 */
class AskEndingsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * What one assistant message of fake-claude's ask scenarios streams: 200 input and 20 output tokens at the bundled
     * Opus prices (4 and 20 USD per million). {@code ask-slow} waits a minute after its first one.
     */
    static final String ONE_MESSAGE = "0.0012";

    /** What {@code ask-slow} streams before it is stopped at 2 s: its first assistant message. */
    private static final String SLOW_STREAMED = ONE_MESSAGE;

    /** What {@code ask-propose-then-canary} streams before the canary stops it: six assistant messages. */
    private static final String CANARY_STREAMED = "0.0072";

    @TempDir
    Path temp;

    private AskHarness h;
    private FindingKey finding;
    private String message;

    @BeforeEach
    void setUp() throws Exception {
        h = new AskHarness(temp);
        finding = h.reviewed();
        message = h.userMessage(finding, "Isn't the error handled by the caller?", Optional.empty());
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private AskOutcome ask(String scenario, TestAskContext context) throws Exception {
        h.scenario(scenario);
        JobId job = h.job(finding, message);
        return h.handler().ask(job, h.jobs.get(job).params(), context);
    }

    private JobId lastJob() {
        return h.jobs.keySet().stream()
                .max(java.util.Comparator.comparing(JobId::value))
                .orElseThrow();
    }

    private List<ThreadMessage> answers() {
        return h.thread(finding).stream()
                .filter(m -> m.author().kind() != Author.Kind.USER)
                .toList();
    }

    private List<String> argv() throws Exception {
        List<String> calls = h.calls();
        assertThat(calls).hasSize(1);
        List<String> argv = new ArrayList<>();
        JSON.readTree(calls.getFirst()).forEach(n -> argv.add(n.asString()));
        return argv;
    }

    private JdbcClient jdbc() {
        return JdbcClient.create(h.db.dataSource());
    }

    // ------------------------------------------------------------------ T4-1, T4-6: what a stopped reply is charged

    @Test
    void aReplyStoppedAtItsMaximumDurationIsChargedWhatItStreamed() throws Exception {
        h.maxDuration = Duration.ofSeconds(2);
        TestAskContext context = new TestAskContext();

        AskOutcome outcome = ask("ask-slow", context);

        assertThat(outcome.code()).as(outcome.describe()).contains("TIMED_OUT");
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo(SLOW_STREAMED));
        assertThat(h.runs().find(lastJob()).orElseThrow().costUsd()).isEqualTo(Double.parseDouble(SLOW_STREAMED));
    }

    @Test
    void aReplyAbortedBySafetyCheckIsChargedWhatItStreamed() throws Exception {
        TestAskContext context = new TestAskContext();

        AskOutcome outcome = ask("ask-propose-then-canary", context);

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.ABORTED);
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo(CANARY_STREAMED));
        assertThat(h.runs().find(lastJob()).orElseThrow().costUsd()).isEqualTo(Double.parseDouble(CANARY_STREAMED));
    }

    @Test
    void aCallWithAResultIsChargedItsOwnCostAndOneWithoutTheLargerOfThatAndTheEstimate() {
        ResultEvent.Usage usage = new ResultEvent.Usage(10, 0, 0, 5, new ResultEvent.OutputTokensDetails(0));

        assertThat(AskHandler.charged(outcome(0.14, 0.5, Optional.of(usage)))).isEqualByComparingTo("0.14");
        assertThat(AskHandler.charged(outcome(0, 0.37, Optional.empty()))).isEqualByComparingTo("0.37");
        assertThat(AskHandler.charged(outcome(0.6, 0.37, Optional.empty()))).isEqualByComparingTo("0.6");
        assertThat(AskHandler.charged(outcome(0, 0.1234567, Optional.empty())).scale())
                .isEqualTo(6);
    }

    @Test
    void theChargeComesFirstSoAFailureRecordingTheRunNeverSkipsIt() throws Exception {
        // Recording the call on the ask_run row fails
        jdbc().sql("""
                        CREATE TRIGGER fail_record_call BEFORE UPDATE OF cost_usd ON ask_run
                        BEGIN SELECT RAISE(ABORT, 'the disk is full'); END
                        """).update();
        TestAskContext context = new TestAskContext();

        AskOutcome outcome = ask("ask-reply", context);

        assertThat(outcome.code()).as(outcome.describe()).contains("INTERNAL_ERROR");
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.09"));
    }

    // ------------------------------------------------------------------ T4-2: an aborted run keeps nothing acceptable

    @Test
    void anAbortAfterTheReplyLapsesItsProposalsAndSaysItReplied() throws Exception {
        AskOutcome outcome = ask("ask-propose-then-canary", new TestAskContext());

        JobId job = lastJob();
        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.code()).contains("SANDBOX_INACTIVE");
        List<ThreadMessage> answers = answers();
        assertThat(answers).hasSize(2);
        ThreadMessage reply = answers.get(0);
        ThreadMessage system = answers.get(1);
        assertThat(reply.author()).isEqualTo(Author.agent());
        assertThat(system.author()).isEqualTo(Author.system());
        assertThat(system.text())
                .isEqualTo("Skeptic stopped the agent after it replied (SANDBOX_INACTIVE): a safety check of the run"
                        + " failed. Anything it proposed was withdrawn. Read its reply with care.");
        // Nothing the run proposed can be accepted
        assertThat(h.edits.proposals(finding)).isEmpty();
        List<ClosedEdit> lapsed = h.edits.closed(finding);
        assertThat(lapsed).hasSize(2).allSatisfy(c -> {
            assertThat(c.state()).isEqualTo(EditState.REPLACED);
            assertThat(c.reason())
                    .contains("Skeptic stopped the agent's run (SANDBOX_INACTIVE): a safety check failed, so this"
                            + " proposal lapsed");
            assertThat(c.edit().proposal().orElseThrow().job()).isEqualTo(job);
        });
        List<FindingEvent> events = h.history.of(finding, Optional.empty(), 100).stream()
                .filter(e -> e.operation() == EventOperation.PROPOSAL_LAPSED)
                .toList();
        assertThat(events).singleElement().satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.system()));
    }

    @Test
    void anAbortBeforeAnyReplySaysSoAndLapsesWhatItProposed() {
        assertThat(AskOutcome.of(JobStatus.ABORTED, "SANDBOX_INACTIVE", "x").systemText())
                .contains("Skeptic stopped the agent before it replied (SANDBOX_INACTIVE): a safety check of the run"
                        + " failed. Anything it proposed was withdrawn.");
    }

    // ------------------------------------------------------------------ T4-3: a note posted while the ask waits

    @Test
    void aNotePostedWhileTheAskWaitsNeverStopsIt() throws Exception {
        h.scenario("ask-reply");
        JobId job = h.job(finding, message);
        // The user posts a note (no ask) while the reply still waits in the ask lane
        h.userMessage(finding, "One more thing: see OrgFilter.", Optional.empty());

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(answers()).singleElement().satisfies(reply -> {
            assertThat(reply.author()).isEqualTo(Author.agent());
            assertThat(reply.replyTo()).contains(message);
        });
        assertThat(h.calls()).hasSize(1);
    }

    @Test
    void aLaterQuestionThatWasAnsweredRefusesTheAskAndTheThreadIsTold() throws Exception {
        String later = h.userMessage(finding, "And the admin path?", Optional.empty());
        PostOutcome answered = h.threads.post(
                finding,
                Author.system(),
                "The reply was cancelled (CANCELLED).",
                Optional.empty(),
                Optional.of(JobId.of(h.ids.next())),
                Optional.of(AskHarness.HEAD),
                Optional.of(later));
        assertThat(answered).isInstanceOf(PostOutcome.Posted.class);

        AskOutcome outcome = ask("ask-reply", new TestAskContext());

        assertThat(outcome.code()).contains("NOT_LATEST_MESSAGE");
        assertThat(h.calls()).isEmpty();
        ThreadMessage told = answers().getLast();
        assertThat(told.author()).isEqualTo(Author.system());
        assertThat(told.job()).contains(lastJob());
        assertThat(told.replyTo()).contains(message);
        assertThat(told.text()).isEqualTo("The agent's reply failed (NOT_LATEST_MESSAGE). Ask again to try once more.");
    }

    @Test
    void aLaterQuestionAnAskRanOnRefusesTheAsk() throws Exception {
        String later = h.userMessage(finding, "And the admin path?", Optional.empty());
        new AskRunRepository(h.db.dataSource())
                .start(new AskRunRepository.Start(
                        JobId.of(h.ids.next()),
                        AskHarness.PR,
                        finding,
                        later,
                        AskHarness.HEAD,
                        AskHarness.MERGE_BASE,
                        h.runBase.resolve("other"),
                        AskHarness.MODEL,
                        "medium",
                        new BigDecimal("2"),
                        h.clock.instant()));

        AskOutcome outcome = ask("ask-reply", new TestAskContext());

        assertThat(outcome.code()).contains("NOT_LATEST_MESSAGE");
        assertThat(h.calls()).isEmpty();
    }

    // ------------------------------------------------------------------ T4-4: the grants of running jobs are reserved

    @Test
    void theReplyIsGrantedOnlyWhatTheRunningJobsLeave() throws Exception {
        h.reviewGrant = new BigDecimal("3");
        // Another reply running on the head, granted 2 and 0.50 recorded: 1.50 reserved
        running("ask_run", AskHarness.HEAD, "2", "0.5");
        // A review running on the head with 1 recorded: 3 - 1 = 2 reserved
        running("review_run", AskHarness.HEAD, null, "1");
        // Neither one on another head nor one that ended counts
        running("ask_run", AskHarness.REREVIEW, "2", "0");
        running("review_run", AskHarness.REREVIEW, null, "0");
        String ended = running("ask_run", AskHarness.HEAD, "2", "0");
        jdbc().sql("UPDATE ask_run SET status = 'SUCCEEDED' WHERE job_id = ?")
                .param(ended)
                .update();

        AskOutcome outcome = ask("ask-reply", new TestAskContext(new BigDecimal("4.75")));

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        // 4.75 remaining less 3.50 reserved
        assertThat(h.runs().find(lastJob()).orElseThrow().budgetUsd()).isEqualByComparingTo("1.25");
        List<String> argv = argv();
        assertThat(new BigDecimal(argv.get(argv.indexOf("--max-budget-usd") + 1)))
                .isEqualByComparingTo("1.25");
    }

    @Test
    void nothingIsGrantedWhenTheRunningJobsReserveAllThatRemains() throws Exception {
        h.reviewGrant = new BigDecimal("20");
        running("review_run", AskHarness.HEAD, null, "0");

        AskOutcome outcome = ask("ask-reply", new TestAskContext(new BigDecimal("15")));

        assertThat(outcome.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(outcome.code()).contains("NO_BUDGET");
        assertThat(h.calls()).isEmpty();
    }

    /** A {@code RUNNING} row of another job on PR 101: an ask run granted {@code budget}, or a review run. */
    private String running(String table, CommitSha head, String budget, String cost) {
        String job = h.ids.next();
        if (table.equals("ask_run")) {
            jdbc().sql("""
                            INSERT INTO ask_run (job_id, pr, finding_key, message_id, head_sha, merge_base, run_dir,
                                model, effort, budget_usd, cost_usd, status, started_at)
                            VALUES (?, 101, ?, ?, ?, ?, ?, 'm', 'medium', ?, ?, 'RUNNING', ?)
                            """)
                    .params(
                            job,
                            finding.value(),
                            h.ids.next(),
                            head.hex(),
                            AskHarness.MERGE_BASE.hex(),
                            h.runBase.resolve(job).toString(),
                            Double.parseDouble(budget),
                            Double.parseDouble(cost),
                            h.clock.instant().toString())
                    .update();
        } else {
            jdbc().sql("""
                            INSERT INTO review_run (job_id, pr, head_sha, merge_base, run_dir, cost_usd, status,
                                started_at)
                            VALUES (?, 101, ?, ?, ?, ?, 'RUNNING', ?)
                            """)
                    .params(
                            job,
                            head.hex(),
                            AskHarness.MERGE_BASE.hex(),
                            h.runBase.resolve(job).toString(),
                            Double.parseDouble(cost),
                            h.clock.instant().toString())
                    .update();
        }
        return job;
    }

    // ------------------------------------------------------------------ T3-1: the token outlives the deadline

    @Test
    void theTokenOutlivesTheRunsDeadlineByTheMargin() throws Exception {
        h.maxDuration = Duration.ofMinutes(5);

        ask("ask-reply", new TestAskContext());

        assertThat(h.tokens.askValidities).containsExactly(Duration.ofMinutes(7));
        assertThat(AskHandler.TOKEN_MARGIN).isEqualTo(Duration.ofMinutes(2));
    }

    // ------------------------------------------------------------------ T4-5: runs the last process left

    @Test
    void aRunTheLastProcessLeftIsSealedToldAndItsProposalsLapse() throws Exception {
        JobId job = JobId.of(h.ids.next());
        new AskRunRepository(h.db.dataSource())
                .start(new AskRunRepository.Start(
                        job,
                        AskHarness.PR,
                        finding,
                        message,
                        AskHarness.HEAD,
                        AskHarness.MERGE_BASE,
                        h.runDir(job),
                        AskHarness.MODEL,
                        "medium",
                        new BigDecimal("2"),
                        h.clock.instant()));
        AskScope scope = new AskScope(job, AskHarness.PR, AskHarness.MERGE_BASE, AskHarness.HEAD, finding, message);
        assertThat(h.sink.propose(scope, new ProposalSubmission.SeverityChange(Severity.NIT, "The filter guards it.")))
                .isInstanceOf(AskResult.Accepted.class);
        AskHandler handler = h.handler();

        assertThat(handler.sealLeftRuns()).isEqualTo(1);

        AskRuns.AskRun run = h.runs().find(job).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(run.reasonCode()).contains("APP_STOPPED");
        ThreadMessage told = answers().getLast();
        assertThat(told.author()).isEqualTo(Author.system());
        assertThat(told.job()).contains(job);
        assertThat(told.replyTo()).contains(message);
        assertThat(told.head()).contains(AskHarness.HEAD);
        assertThat(told.text())
                .isEqualTo("The reply was interrupted (APP_STOPPED) and is not resumed. Ask again for a fresh reply.");
        assertThat(run.systemMessage()).contains(told.id());
        assertThat(h.edits.proposals(finding)).isEmpty();
        assertThat(h.edits.closed(finding)).singleElement().satisfies(c -> {
            assertThat(c.state()).isEqualTo(EditState.REPLACED);
            assertThat(c.reason()).contains(AskHandler.STOPPED_LAPSE);
            // Attached to the message that says how the turn ended
            assertThat(c.edit().proposal().orElseThrow().message()).contains(told.id());
        });
        // Sealed: nothing more is taken, and a second start-up finds nothing left
        assertThat(h.sink.reply(scope, "late")).isInstanceOf(AskResult.Rejected.class);
        assertThat(handler.sealLeftRuns()).isZero();
    }

    private static RunOutcome outcome(double callCost, double estimate, Optional<ResultEvent.Usage> usage) {
        return new RunOutcome(
                usage.isPresent() ? RunStatus.SUCCEEDED : RunStatus.CANCELLED,
                Optional.empty(),
                Optional.empty(),
                Optional.of(0),
                Optional.empty(),
                Optional.empty(),
                callCost,
                callCost,
                estimate,
                usage,
                1,
                Optional.empty(),
                List.of(),
                List.of(),
                List.of(),
                Path.of("/nowhere/trace.jsonl"),
                List.of(),
                List.of(),
                List.of());
    }
}
