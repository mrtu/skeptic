package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.mcp.auth.BearerToken;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code ASK} handler against fake-claude (THR-4): each ending of an agent's turn, what the thread, the
 * {@code ask_run} row, the history and the cost say of it. The scenarios' MCP calls reach the real sink through
 * {@link AskMcpServer}, by the job's own token.
 */
class AskHandlerTest {
    private static final ObjectMapper JSON = new ObjectMapper();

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

    private ThreadMessage onlySystemMessage() {
        List<ThreadMessage> answers = answers();
        assertThat(answers).as("the thread's answers").hasSize(1);
        ThreadMessage system = answers.getFirst();
        assertThat(system.author()).isEqualTo(Author.system());
        assertThat(system.job()).contains(lastJob());
        assertThat(system.replyTo()).contains(message);
        assertThat(system.head()).contains(AskHarness.HEAD);
        return system;
    }

    private List<FindingEvent> events(EventOperation operation) {
        return h.history.of(finding, Optional.empty(), 100).stream()
                .filter(e -> e.operation() == operation)
                .toList();
    }

    @Test
    void askReplyPostsOneAgentMessageWithTheJobHeadAndCost() throws Exception {
        TestAskContext context = new TestAskContext();

        AskOutcome outcome = ask("ask-reply", context);

        JobId job = lastJob();
        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        ThreadMessage reply = answers().getFirst();
        assertThat(answers()).hasSize(1);
        assertThat(reply.author()).isEqualTo(Author.agent());
        assertThat(reply.text()).startsWith("Agreed: `OrgFilter#doFilter`");
        assertThat(reply.job()).contains(job);
        assertThat(reply.head()).contains(AskHarness.HEAD);
        assertThat(reply.replyTo()).contains(message);
        AskRuns.AskRun run = h.runs().find(job).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(run.costUsd()).isEqualTo(0.09);
        assertThat(run.reply()).contains(reply.id());
        assertThat(run.systemMessage()).isEmpty();
        assertThat(run.finding()).isEqualTo(finding);
        assertThat(run.message()).isEqualTo(message);
        assertThat(run.head()).isEqualTo(AskHarness.HEAD);
        assertThat(run.model()).isEqualTo(AskHarness.MODEL);
        assertThat(run.effort()).isEqualTo("medium");
        assertThat(run.sessionId()).contains("ask-reply-session");
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.09"));
        assertThat(context.stages()).containsExactly("prepare", "run", "seal");
        assertThat(events(EventOperation.MESSAGE_POSTED))
                .filteredOn(e -> e.refs().message().equals(Optional.of(reply.id())))
                .singleElement()
                .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.askJob(job)));
    }

    @Test
    void askProposeStoresProposalsAttachedToTheReplyAndChangesNothingElse() throws Exception {
        byte[] file = Files.readAllBytes(h.reviewsDir.resolve(AskHarness.REVIEW_NAME));

        AskOutcome outcome = ask("ask-propose-101", new TestAskContext());

        JobId job = lastJob();
        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        ThreadMessage reply = answers().getFirst();
        List<Proposal> proposals = h.edits.proposals(finding);
        assertThat(proposals).extracting(Proposal::kind).containsExactly(ProposalKind.SEVERITY, ProposalKind.EVIDENCE);
        assertThat(proposals).allSatisfy(p -> {
            assertThat(p.edit().proposal().orElseThrow().job()).isEqualTo(job);
            assertThat(p.edit().proposal().orElseThrow().message()).contains(reply.id());
        });
        assertThat(events(EventOperation.PROPOSAL_MADE))
                .hasSize(2)
                .allSatisfy(e -> assertThat(e.actor()).isEqualTo(Actor.askJob(job)));
        // Proposals wait for the user: nothing pending, nothing exported, the review file as it was
        assertThat(h.edits.pending(AskHarness.PR)).isEmpty();
        assertThat(events(EventOperation.EXPORTED)).isEmpty();
        assertThat(h.reviewsDir.resolve(AskHarness.REVIEW_NAME)).hasBinaryContent(file);
        try (var listed = Files.list(h.reviewsDir)) {
            assertThat(listed.toList()).hasSize(1);
        }
    }

    @Test
    void askNoReplySaysSoInSkepticsWordsAndRecordsTheSpend() throws Exception {
        TestAskContext context = new TestAskContext();

        AskOutcome outcome = ask("ask-no-reply", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("NO_REPLY");
        assertThat(onlySystemMessage().text()).isEqualTo(AskOutcome.NO_REPLY_TEXT);
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.04"));
        AskRuns.AskRun run = h.runs().find(lastJob()).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.FAILED);
        assertThat(run.reasonCode()).contains("NO_REPLY");
        assertThat(run.systemMessage()).contains(onlySystemMessage().id());
        assertThat(run.reply()).isEmpty();
    }

    @Test
    void aBudgetStopKeepsTheProposalAndSaysSo() throws Exception {
        TestAskContext context = new TestAskContext();

        AskOutcome outcome = ask("ask-budget-exceeded", context);

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        ThreadMessage system = onlySystemMessage();
        assertThat(system.text())
                .contains("budget")
                .contains("(" + outcome.code().orElseThrow() + ")");
        assertThat(context.cost()).hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo("0.4"));
        // The proposal stays, made by this job, whose only message is the system one
        assertThat(h.edits.proposals(finding)).singleElement().satisfies(p -> {
            assertThat(p.kind()).isEqualTo(ProposalKind.SEVERITY);
            assertThat(p.edit().proposal().orElseThrow().job()).isEqualTo(lastJob());
        });
    }

    @Test
    void aCrashSaysSoWithTheCodeAndNeverTheModelsText() throws Exception {
        AskOutcome outcome = ask("ask-crash", new TestAskContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        String text = onlySystemMessage().text();
        assertThat(text).contains("(" + outcome.code().orElseThrow() + ")");
        assertThat(text).doesNotContain("crash", "img", "ignore", "post this");
        assertThat(h.runs().find(lastJob()).orElseThrow().costUsd()).isEqualTo(0.03);
    }

    @Test
    void aCanaryBreachAbortsAndSaysSo() throws Exception {
        AskOutcome outcome = ask("ask-canary-breach", new TestAskContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.code()).contains("SANDBOX_INACTIVE");
        assertThat(onlySystemMessage().text()).contains("(SANDBOX_INACTIVE)");
    }

    @Test
    void aSystemInitWithBashAbortsBeforeTheAgentDoesAnything() throws Exception {
        AskOutcome outcome = ask("ask-bash", new TestAskContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.code()).contains("UNEXPECTED_TOOL");
        assertThat(onlySystemMessage().text()).contains("(UNEXPECTED_TOOL)");
    }

    @Test
    void aCancelEndsCancelledWithOneSystemMessageAndTheSpend() throws Exception {
        TestAskContext context = new TestAskContext();
        cancelOnceRunning(context, false);

        AskOutcome outcome = ask("ask-slow", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(onlySystemMessage().text()).isEqualTo("The reply was cancelled (CANCELLED).");
        // No result arrived: charged what the one assistant message streamed (T4-1)
        assertThat(context.cost())
                .hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo(AskEndingsTest.ONE_MESSAGE));
        assertThat(h.runs().find(lastJob()).orElseThrow().status()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void aShutdownEndsInterruptedNotResumedWithOneSystemMessage() throws Exception {
        TestAskContext context = new TestAskContext();
        cancelOnceRunning(context, true);

        AskOutcome outcome = ask("ask-slow", context);

        assertThat(outcome.status()).isEqualTo(JobStatus.INTERRUPTED);
        assertThat(onlySystemMessage().text()).contains("(INTERRUPTED)", "not resumed", "Ask again");
        assertThat(context.cost())
                .hasValueSatisfying(c -> assertThat(c).isEqualByComparingTo(AskEndingsTest.ONE_MESSAGE));
    }

    @Test
    void aReplyPastTheMaximumDurationIsStoppedAndSaysSo() throws Exception {
        h.maxDuration = Duration.ofSeconds(2);

        AskOutcome outcome = ask("ask-slow", new TestAskContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("TIMED_OUT");
        assertThat(onlySystemMessage().text()).contains("(TIMED_OUT)");
    }

    /**
     * Cancels, or shuts down, once claude wrote its first assistant message, which {@code ask-slow} follows with a
     * minute's wait: the call has streamed exactly that message's usage.
     */
    private void cancelOnceRunning(TestAskContext context, boolean shutdown) {
        Thread watcher = new Thread(() -> {
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                Optional<Path> trace = h.jobs.keySet().stream()
                        .map(j -> h.runDir(j).resolve("trace.jsonl"))
                        .filter(Files::exists)
                        .findFirst();
                try {
                    if (trace.isPresent() && Files.readString(trace.get()).contains("\"type\":\"assistant\"")) {
                        if (shutdown) {
                            context.shutDown();
                        } else {
                            context.cancel();
                        }
                        return;
                    }
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        watcher.setDaemon(true);
        watcher.start();
    }

    @Test
    void theCallGetsWhatRemainsUnderTheCapWhenThatIsLessThanTheBudget() throws Exception {
        AskOutcome outcome = ask("ask-reply", new TestAskContext(new BigDecimal("0.40")));

        assertThat(outcome.status()).isEqualTo(JobStatus.SUCCEEDED);
        List<String> argv = argv();
        assertThat(argv.get(argv.indexOf("--max-budget-usd") + 1)).isEqualTo("0.4");
        assertThat(h.runs().find(lastJob()).orElseThrow().budgetUsd()).isEqualByComparingTo("0.40");
    }

    @Test
    void theCallGetsTheAskBudgetWhenMoreRemains() throws Exception {
        ask("ask-reply", new TestAskContext(new BigDecimal("12.50")));

        List<String> argv = argv();
        assertThat(argv.get(argv.indexOf("--max-budget-usd") + 1)).isEqualTo("2");
        assertThat(argv.get(argv.indexOf("--effort") + 1)).isEqualTo("medium");
        assertThat(argv.get(argv.indexOf("--model") + 1)).isEqualTo(AskHarness.MODEL);
    }

    @Test
    void withNothingLeftUnderTheCapTheJobEndsBeforeClaudeStarts() throws Exception {
        AskOutcome outcome = ask("ask-reply", new TestAskContext(BigDecimal.ZERO));

        assertThat(outcome.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(outcome.reasonText()).startsWith("NO_BUDGET: ");
        assertThat(h.calls()).isEmpty();
        assertThat(h.runDir(lastJob())).doesNotExist();
        assertThat(onlySystemMessage().text()).contains("(NO_BUDGET)");
    }

    @Test
    void aClosedPreflightGateAbortsBeforeClaudeStarts() throws Exception {
        h.gate = () -> Optional.of("the pre-flight has not passed");

        AskOutcome outcome = ask("ask-reply", new TestAskContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.code()).contains("PREFLIGHT_NOT_PASSED");
        assertThat(h.calls()).isEmpty();
        assertThat(onlySystemMessage().text()).contains("(PREFLIGHT_NOT_PASSED)");
    }

    @Test
    void theTokenIsRevokedWhenTheJobEnds() throws Exception {
        ask("ask-reply", new TestAskContext());

        String header = JSON.readTree(
                        Files.readString(h.runDir(lastJob()).resolve("control/mcp.json"), StandardCharsets.UTF_8))
                .at("/mcpServers/skeptic/headers/Authorization")
                .asString();
        BearerToken token = new BearerToken(header.substring("Bearer ".length()));
        assertThat(h.tokens.validateAsk(token)).isEmpty();
        assertThat(h.mcp.received()).allSatisfy(r -> assertThat(r.job()).contains(lastJob()));
    }

    @Test
    void aTargetOtherThanFindingIsInvalidAndPostsNothing() throws Exception {
        JobId job = h.job(
                Optional.of(AskHarness.HEAD),
                "{\"target\":\"LINE\",\"finding\":\"" + finding.value() + "\",\"message\":\"" + message + "\"}");

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("INVALID_PARAMS");
        assertThat(answers()).isEmpty();
        assertThat(h.calls()).isEmpty();
    }

    @Test
    void aMessageWithALaterQuestionAnsweredIsRefusedAndTheThreadIsTold() throws Exception {
        String later = h.userMessage(finding, "A question asked after it.", Optional.empty());
        h.threads.post(
                finding,
                Author.system(),
                AskOutcome.NO_REPLY_TEXT,
                Optional.empty(),
                Optional.of(JobId.of(h.ids.next())),
                Optional.of(AskHarness.HEAD),
                Optional.of(later));

        AskOutcome outcome = ask("ask-reply", new TestAskContext());

        assertThat(outcome.code()).contains("NOT_LATEST_MESSAGE");
        assertThat(answers()).hasSize(2);
        assertThat(answers().getLast().replyTo()).contains(message);
        assertThat(h.calls()).isEmpty();
    }

    @Test
    void aJobOnAFindingOfAnotherPrIsInvalid() throws Exception {
        JobId job = h.job(
                Optional.of(AskHarness.HEAD),
                new AskParams(FindingKey.of("01JF5Q7A0000000000000F1ND9"), message).toJson());

        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());

        assertThat(outcome.code()).contains("FINDING_NOT_FOUND");
        assertThat(h.calls()).isEmpty();
    }

    @Test
    void anAskIsNeverRunTwice() throws Exception {
        ask("ask-reply", new TestAskContext());
        JobId job = lastJob();

        AskOutcome again = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());

        assertThat(again.code()).contains("ALREADY_RAN");
        assertThat(answers()).hasSize(1);
        assertThat(h.calls()).hasSize(1);
    }

    @Test
    void handleReturnsOnAReplyAndThrowsTheEndingOtherwise() throws Exception {
        h.scenario("ask-reply");
        JobId replied = h.job(finding, message);
        TestAskContext context = new TestAskContext();
        h.handler().handle(replied, h.jobs.get(replied).params(), context);
        assertThat(context.hasReachedOutcome()).isTrue();

        String next = h.userMessage(finding, "And the other caller?", Optional.empty());
        h.scenario("ask-no-reply");
        JobId silent = h.job(finding, next);
        assertThatThrownBy(() -> h.handler().handle(silent, h.jobs.get(silent).params(), new TestAskContext()))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason()).startsWith("NO_REPLY: ");
                });
    }

    @Test
    void aShutdownReturnsSoTheQueueKeepsItsInterrupted() throws Exception {
        h.scenario("ask-slow");
        JobId job = h.job(finding, message);
        TestAskContext context = new TestAskContext();
        cancelOnceRunning(context, true);

        h.handler().handle(job, h.jobs.get(job).params(), context);

        assertThat(context.hasReachedOutcome()).isFalse();
        assertThat(h.runs().find(job).orElseThrow().status()).isEqualTo(JobStatus.INTERRUPTED);
    }

    private List<String> argv() throws Exception {
        List<String> calls = h.calls();
        assertThat(calls).hasSize(1);
        List<String> argv = new java.util.ArrayList<>();
        JSON.readTree(calls.getFirst()).forEach(n -> argv.add(n.asString()));
        return argv;
    }
}
