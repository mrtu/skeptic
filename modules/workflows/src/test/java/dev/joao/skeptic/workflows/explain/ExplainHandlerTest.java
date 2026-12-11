package dev.joao.skeptic.workflows.explain;

import static dev.joao.skeptic.workflows.explain.ExplainHarness.ADD;
import static dev.joao.skeptic.workflows.explain.ExplainHarness.SUBTRACT;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.mcp.explain.Explanation;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code EXPLAIN} job end to end with fake-claude (AI-9): it runs only on a request the API wrote and only once,
 * pins the request's head and plan, needs the gate and some budget, gives the agent the stories' context, and stores
 * what {@code submit_explanation} kept with its cost and the overlay commits it read.
 */
class ExplainHandlerTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    java.nio.file.Path temp;

    private ExplainHarness h;

    @BeforeEach
    void setUp() throws Exception {
        h = new ExplainHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private Explanations.Stored stored(JobId job) {
        return h.explanations.ofJob(job).orElseThrow();
    }

    private List<String> argv() throws Exception {
        List<String> out = new ArrayList<>();
        JSON.readTree(h.args().orElseThrow()).path("argv").forEach(n -> out.add(n.asString()));
        return out;
    }

    @Test
    void anExplanationIsStoredWithWhatTheToolKeptAndItsCost() throws Exception {
        JobId job = h.requestedJob();
        TestExplainContext context = new TestExplainContext();

        ExplainOutcome outcome = h.run(job, context);

        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        Explanations.Stored stored = stored(job);
        assertThat(stored.status()).isEqualTo("SUCCEEDED");
        assertThat(stored.stories()).extracting(Explanation.Story::story).containsExactly("S1");
        assertThat(stored.stories().getFirst().flowSummary()).startsWith("Saving goes through");
        assertThat(stored.stories().getFirst().stageNotes())
                .extracting(Explanation.StageNote::symbol)
                .containsExactly(ADD.value(), SUBTRACT.value());
        // The note outside the tree, and story S9
        assertThat(stored.dropped()).isEqualTo(2);
        assertThat(stored.droppedReasons()).hasSize(2);
        assertThat(stored.costUsd()).isEqualTo(0.42);
        assertThat(stored.budgetUsd()).contains(new BigDecimal("5.0"));
        assertThat(stored.finishedAt()).isPresent();
        assertThat(context.cost()).contains(new BigDecimal("0.420000"));
        assertThat(context.model()).contains("claude-opus-5-5 medium");
        assertThat(context.stages()).containsExactly("prepare", "run", "seal");
        assertThat(h.events.types(job)).contains("explain-outcome");
    }

    @Test
    void theAgentGetsTheTreeTheSignaturesAndTheHunksInsideTheChangedSymbol() throws Exception {
        JobId job = h.requestedJob();
        h.run(job, new TestExplainContext());
        java.nio.file.Path context = h.runDir(job).resolve("work/context");

        String stories = Files.readString(context.resolve("stories.md"));
        assertThat(stories)
                .contains("- [" + ADD.value() + "] Calculator#add")
                .contains("  * [" + SUBTRACT.value() + "] Calculator#subtract  (changed: body)")
                .contains("public int subtract(int a, int b)");
        String changes = Files.readString(context.resolve("changes.md"));
        assertThat(changes).contains("+    public int subtract(int a, int b) {").contains("+        return a - b;");
        assertThat(argv()).contains("--model", "claude-opus-5-5", "--effort", "medium");
    }

    @Test
    void theOverlayCommitsOfTheStoriesModulesAreRecordedAndItsNotesGiven() throws Exception {
        h.overlay = new ExplainOverlay() {
            @Override
            public Optional<String> moduleOf(RepoPath path) {
                return path.value().startsWith("src/main/java/io/example/core/")
                        ? Optional.of("core")
                        : Optional.empty();
            }

            @Override
            public Optional<String> commitOf(String module, CommitSha viewed) {
                return Optional.of("c0ffee" + module);
            }

            @Override
            public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
                return symbol.equals(SUBTRACT)
                        ? List.of(new OverlayNote(
                                "core", "contract", Optional.of(symbol), Optional.empty(), "never negative", true))
                        : List.of();
            }
        };
        JobId job = h.requestedJob();

        h.run(job, new TestExplainContext());

        assertThat(stored(job).overlay())
                .containsExactly(new Explanations.ModuleCommit("core", Optional.of("c0ffeecore")));
        assertThat(Files.readString(h.runDir(job).resolve("work/context/overlay.md")))
                .contains("[core, contract, stale] never negative");
    }

    @Test
    void aJobWhoseRequestTheApiDidNotWriteNeverRuns() throws Exception {
        JobId job = h.job(new ExplainParams(h.ids.next()).toJson());

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("NOT_REQUESTED");
        assertThat(h.args()).isEmpty();
        assertThat(h.runDir(job)).doesNotExist();
    }

    @Test
    void aJobCannotClaimAnotherPrsRequest() throws Exception {
        // A request the user made for PR 102, named by an EXPLAIN job of PR 101
        String other = h.ids.next();
        h.explanations.request(new Explanations.Request(
                other,
                dev.joao.skeptic.core.model.PrNumber.of(102),
                ExplainHarness.HEAD,
                ExplainHarness.MERGE_BASE,
                ExplainHarness.PLAN_JOB,
                ExplainHarness.MODEL,
                "medium",
                h.clock.instant()));
        JobId job = h.job(new ExplainParams(other).toJson());
        TestExplainContext context = new TestExplainContext();

        ExplainOutcome outcome = h.run(job, context);

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("NOT_REQUESTED");
        Explanations.Stored untouched = h.explanations.find(other).orElseThrow();
        assertThat(untouched.status()).isEqualTo(Explanations.REQUESTED);
        assertThat(untouched.job()).isEmpty();
        assertThat(h.explanations.ofJob(job)).isEmpty();
        assertThat(h.args()).isEmpty();
        assertThat(context.cost()).isEmpty();
        assertThat(h.runDir(job)).doesNotExist();
    }

    @Test
    void aJobNamingARequestNotBoundToItNeverRunsAndLeavesItForItsOwnJob() throws Exception {
        // A request the API wrote, named by a job it did not queue for it (POST /api/jobs, or a forged row)
        String request = h.requested();
        JobId intruder = h.job(new ExplainParams(request).toJson());

        ExplainOutcome outcome = h.run(intruder, new TestExplainContext());

        assertThat(outcome.code()).contains("NOT_REQUESTED");
        assertThat(h.explanations.find(request).orElseThrow().status()).isEqualTo(Explanations.REQUESTED);
        assertThat(h.args()).isEmpty();

        // Its own job, bound to it, still runs it, and the intruder can't take it once it is bound
        JobId own = h.boundJob(request);
        assertThat(h.run(intruder, new TestExplainContext()).code()).contains("NOT_REQUESTED");
        assertThat(h.run(own, new TestExplainContext()).status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void paramsOtherThanARequestAreRefused() throws Exception {
        JobId job = h.job("{\"request\":\"" + h.requested() + "\",\"pr\":102}");

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.code()).contains("INVALID_PARAMS");
        assertThat(h.args()).isEmpty();
    }

    @Test
    void aRequestRunsOnceAndAReplayedJobIsRefused() throws Exception {
        String request = h.requested();
        JobId first = h.boundJob(request);
        h.run(first, new TestExplainContext());
        Explanations.Stored before = stored(first);

        // The same job again, as a resume would run it, and another job naming the same request
        ExplainOutcome again = h.run(first, new TestExplainContext());
        JobId second = h.job(new ExplainParams(request).toJson());
        ExplainOutcome other = h.run(second, new TestExplainContext());

        assertThat(again.code()).contains("ALREADY_RAN");
        assertThat(other.code()).contains("NOT_REQUESTED");
        assertThat(stored(first)).isEqualTo(before);
        assertThat(h.explanations.ofJob(second)).isEmpty();
    }

    @Test
    void aPlanReplacedSinceTheRequestIsNotExplained() throws Exception {
        JobId job = h.requestedJob();
        h.planned(ExplainHarness.HEAD, JobId.of("01JF5Q7A00000000000000PA02"));

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.code()).contains("PLAN_CHANGED");
        assertThat(stored(job).status()).isEqualTo("FAILED");
        assertThat(h.args()).isEmpty();
    }

    @Test
    void aClosedGateAbortsBeforeClaude() throws Exception {
        h.gate = () -> Optional.of("the pre-flight canary failed");
        JobId job = h.requestedJob();

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.ABORTED);
        assertThat(outcome.code()).contains("PREFLIGHT_NOT_PASSED");
        assertThat(h.args()).isEmpty();
    }

    @Test
    void nothingLeftUnderTheCapStopsBeforeClaude() throws Exception {
        JobId job = h.requestedJob();

        ExplainOutcome outcome = h.run(job, new TestExplainContext(new BigDecimal("0.004")));

        assertThat(outcome.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(outcome.code()).contains("NO_BUDGET");
        assertThat(h.args()).isEmpty();
    }

    @Test
    void theBudgetIsTheLesserOfTheExplainCapAndWhatRemains() throws Exception {
        h.run(h.requestedJob(), new TestExplainContext(new BigDecimal("1.379")));
        assertThat(argv().get(argv().indexOf("--max-budget-usd") + 1)).isEqualTo("1.37");

        h.run(h.requestedJob(), new TestExplainContext(new BigDecimal("30")));
        assertThat(argv().get(argv().indexOf("--max-budget-usd") + 1)).isEqualTo("5");

        h.budgetUsd = new BigDecimal("0.75");
        h.run(h.requestedJob(), new TestExplainContext(new BigDecimal("30")));
        assertThat(argv().get(argv().indexOf("--max-budget-usd") + 1)).isEqualTo("0.75");
    }

    @Test
    void aRunWithoutSubmitExplanationFails() throws Exception {
        h.scenario("explain-none");
        JobId job = h.requestedJob();

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.FAILED);
        assertThat(outcome.code()).contains("NO_EXPLANATION");
        assertThat(stored(job).stories()).isEmpty();
        assertThat(stored(job).costUsd()).isEqualTo(0.05);
    }

    @Test
    void aRunStoppedAtItsBudgetEndsBudgetExceeded() throws Exception {
        h.scenario("explain-cost-overrun");
        h.budgetUsd = new BigDecimal("0.50");
        JobId job = h.requestedJob();

        ExplainOutcome outcome = h.run(job, new TestExplainContext());

        assertThat(outcome.status()).isEqualTo(JobStatus.BUDGET_EXCEEDED);
        assertThat(stored(job).status()).isEqualTo("BUDGET_EXCEEDED");
    }

    @Test
    void aCancelBeforeClaudeEndsCancelled() throws Exception {
        JobId job = h.requestedJob();
        TestExplainContext context = new TestExplainContext();
        context.cancel();

        ExplainOutcome outcome = h.run(job, context);

        assertThat(outcome.status()).isEqualTo(JobStatus.CANCELLED);
        assertThat(h.args()).isEmpty();
    }

    @Test
    void handleThrowsTheOutcomeOfAFailure() throws Exception {
        JobId job = h.job(new ExplainParams(h.ids.next()).toJson());

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> h.handler().handle(job, h.jobs.get(job).params(), new TestExplainContext()))
                .isInstanceOf(dev.joao.skeptic.jobs.JobOutcomeException.class)
                .hasMessageContaining("NOT_REQUESTED");
    }

    @Test
    void theStoredExplanationReadsBackAsTheJsonItWasWrittenAs() throws Exception {
        JobId job = h.requestedJob();
        h.run(job, new TestExplainContext());
        JsonNode raw = JSON.readTree(
                Files.readString(ExplainHarness.scenarioPath("explain-submit").resolve("scenario.json")));

        String summary = raw.at("/mcp_calls/0/arguments/stories/0/flowSummary").asString();
        assertThat(h.explanations
                        .latest(ExplainHarness.PR)
                        .orElseThrow()
                        .stories()
                        .getFirst()
                        .flowSummary())
                .isEqualTo(summary);
    }
}
